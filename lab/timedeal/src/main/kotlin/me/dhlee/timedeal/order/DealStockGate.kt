package me.dhlee.timedeal.order

import me.dhlee.timedeal.deal.TimeDealRepository
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.RedisScript
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Component
import java.time.Duration
import java.time.Instant

/**
 * DB 재고 차감(딜 행 락) 앞에서 Redis로 요청을 거른다. 구매자 확인과 재고 차감을 스크립트 하나로 원자적으로 한다.
 *
 * - 재고의 기준은 DB다. Redis 재고는 DB보다 많아도 안전하다(DB 조건부 차감이 막는다).
 *   DB보다 적으면 팔 수 있는 재고를 못 판다.
 * - 그래서 예약마다 사용자와 기한을 남긴다. DB 처리 뒤 confirm이나 settle이 그 기록을 지운다.
 *   둘 다 못 하고 앱이 죽으면 기록이 남고, 기한이 지나면 대사(StockReconciler)가 재고를 되돌린다.
 * - 기록을 지운 쪽만 재고를 되돌리므로, 요청의 정리와 대사가 겹쳐도 재고는 한 번만 늘어난다.
 * - 예약마다 요청이 만든 토큰을 함께 남기고, 확정과 정리는 토큰이 같을 때만 기록을 지운다.
 *   사용자 id만 보면, Redis 키가 유실된 뒤 같은 사용자의 새 예약을 이전 요청의 늦은 확정이 지울 수 있다.
 * - DB가 품절을 확인하면 재고를 SOLD_OUT_MARK(-1)로 쓴다. 재입고·취소가 없어 DB 품절은 되돌아가지 않으므로,
 *   그 뒤에는 정리와 대사가 기록만 지우고 재고를 늘리지 않는다.
 * - 재고 키가 없으면 DB의 남은 수량으로 처음 한 번 채운다. 두 요청이 동시에 채워도 먼저 쓴 값만 남는다(SET NX).
 * - Redis 장애 시에는 거르지 않고 DB 경로로 처리한다(fail-open).
 */
@Component
class DealStockGate(
    private val redis: StringRedisTemplate,
    private val timeDealRepository: TimeDealRepository,
    // 기한을 짧게 잡아 진행 중인 예약을 회수해도 Redis 재고가 DB보다 많아질 뿐이라 안전하다. 길면 누수가 오래 간다.
    @Value("\${timedeal.reservation.ttl:10s}") private val reservationTtl: Duration = Duration.ofSeconds(10),
) {
    enum class Decision {
        /** 이미 산 사용자다. 재고를 건드리지 않았다. */
        BUYER,

        /** Redis 재고가 0 이하다. DB를 거치지 않고 품절로 끝낸다. */
        SOLD_OUT,

        /** Redis 재고를 1 줄이고 예약을 기록했다. 주문이 확정되면 confirm, 아니면 settle을 불러야 한다. */
        RESERVED,

        /** 거르지 못했다(Redis 장애, 없는 딜, 같은 사용자의 예약이 진행 중). 예약 없이 DB 경로로 처리한다. */
        BYPASS,
    }

    /** @param token 이 요청을 가리키는 값. 예약하면 confirm·settle에 같은 값을 넘긴다. */
    fun reserve(
        dealId: Long,
        userId: Long,
        now: Instant,
        token: String,
    ): Decision =
        try {
            val deadline = now.plus(reservationTtl).toEpochMilli()
            runReserve(dealId, userId, deadline, token)
                ?: initializeStock(dealId)?.let { runReserve(dealId, userId, deadline, token) }
                ?: Decision.BYPASS
        } catch (e: DataAccessException) {
            log.warn("재고 게이트 실패, DB 경로로 처리: dealId={}", dealId, e)
            Decision.BYPASS
        }

    /**
     * 예약한 주문이 커밋됐다. 예약 기록을 지우고 구매자로 기록한다. 재고는 그대로 둔다.
     * 둘을 한 스크립트로 하는 이유: 사이에 재시도가 오면 예약도 구매자도 없어 품절을 받는다.
     */
    fun confirm(
        dealId: Long,
        userId: Long,
        token: String,
    ) {
        try {
            redis.execute(
                CONFIRM,
                listOf(reservationsKey(dealId), tokensKey(dealId), DealBuyers.key(dealId)),
                userId.toString(),
                token,
            )
        } catch (e: DataAccessException) {
            log.warn("예약 확정 기록 실패: dealId={}", dealId, e)
        }
    }

    /**
     * DB에서 이 요청의 주문이 만들어지지 않았다(거절, 중복, 예외). 필요한 Redis 변경을 스크립트 하나로 한다.
     * 따로 하면 그 사이에 온 같은 사용자의 재시도가 기존 주문이 있는데도 품절을 받을 수 있다.
     *
     * - token: 예약했으면 그 토큰. 기록의 토큰이 같으면 지우고 재고를 되돌린다(확정 품절이면 되돌리지 않는다).
     * - soldOut: DB가 품절을 확인했다. 재고를 확정 품절로 표시한다.
     * - hasOrder: 같은 사용자의 기존 주문이 DB에 있다. 구매자로 기록한다.
     */
    fun settle(
        dealId: Long,
        userId: Long,
        token: String?,
        soldOut: Boolean,
        hasOrder: Boolean,
    ) {
        if (token == null && !soldOut && !hasOrder) return
        try {
            redis.execute(
                SETTLE,
                listOf(stockKey(dealId), reservationsKey(dealId), DealBuyers.key(dealId), tokensKey(dealId)),
                userId.toString(),
                token ?: "",
                flag(soldOut),
                flag(hasOrder),
            )
        } catch (e: DataAccessException) {
            log.warn("예약 정리 실패: dealId={}", dealId, e)
        }
    }

    /** 기한이 지난 예약의 사용자 id. 대사가 쓴다. */
    fun expiredReservations(
        dealId: Long,
        now: Instant,
        limit: Long,
    ): List<Long> =
        redis
            .opsForZSet()
            .rangeByScore(reservationsKey(dealId), Double.NEGATIVE_INFINITY, now.toEpochMilli().toDouble(), 0, limit)
            .orEmpty()
            .map { it.toLong() }

    /**
     * 대사용 되돌리기. 목록을 읽은 뒤 같은 사용자가 새로 예약했을 수 있으므로, 스크립트 안에서 지금 기록도 만료됐는지 다시 본다.
     *
     * @return 재고를 되돌렸으면 true
     */
    fun releaseExpired(
        dealId: Long,
        userId: Long,
        now: Instant,
    ): Boolean =
        redis.execute(
            RELEASE_EXPIRED,
            listOf(reservationsKey(dealId), stockKey(dealId), tokensKey(dealId)),
            userId.toString(),
            now.toEpochMilli().toString(),
        ) == 1L

    /** 키가 없으면 null. */
    private fun runReserve(
        dealId: Long,
        userId: Long,
        deadline: Long,
        token: String,
    ): Decision? =
        when (
            redis.execute(
                RESERVE,
                listOf(DealBuyers.key(dealId), stockKey(dealId), reservationsKey(dealId), tokensKey(dealId)),
                userId.toString(),
                deadline.toString(),
                token,
            )
        ) {
            3L -> Decision.BYPASS
            2L -> Decision.BUYER
            1L -> Decision.RESERVED
            0L -> Decision.SOLD_OUT
            else -> null
        }

    /** 딜이 없으면 null. */
    private fun initializeStock(dealId: Long): Unit? {
        val deal = timeDealRepository.findByIdOrNull(dealId) ?: return null
        redis.opsForValue().setIfAbsent(stockKey(dealId), deal.remainingQuantity.toString())
        return Unit
    }

    private fun flag(value: Boolean) = if (value) "1" else "0"

    companion object {
        private val log = LoggerFactory.getLogger(DealStockGate::class.java)

        /** DB가 확정한 품절. 0과 달리 정리와 대사가 늘리지 않는다. */
        const val SOLD_OUT_MARK = "-1"

        // TODO: revisit - 클러스터로 가면 세 키가 같은 슬롯에 있도록 해시 태그가 필요하다
        fun stockKey(dealId: Long) = "timedeal:deal:$dealId:stock"

        fun reservationsKey(dealId: Long) = "timedeal:deal:$dealId:reservations"

        /** 사용자 id → 예약 토큰. 예약 기록(Sorted Set)과 항상 함께 쓰고 함께 지운다. */
        fun tokensKey(dealId: Long) = "timedeal:deal:$dealId:reservation-tokens"

        // 3: 같은 사용자의 예약 진행 중, 2: 이미 산 사용자, 1: 예약함, 0: 품절, -1: 재고 키 없음
        private val RESERVE =
            RedisScript.of(
                """
                if redis.call('SISMEMBER', KEYS[1], ARGV[1]) == 1 then return 2 end
                if redis.call('ZSCORE', KEYS[3], ARGV[1]) then return 3 end
                local stock = redis.call('GET', KEYS[2])
                if not stock then return -1 end
                if tonumber(stock) <= 0 then return 0 end
                redis.call('DECR', KEYS[2])
                redis.call('ZADD', KEYS[3], ARGV[2], ARGV[1])
                redis.call('HSET', KEYS[4], ARGV[1], ARGV[3])
                return 1
                """.trimIndent(),
                Long::class.java,
            )

        // KEYS: 예약, 토큰, 구매자 / ARGV: 사용자, 토큰. 토큰이 다르면 다른 요청의 예약이므로 남겨 둔다.
        private val CONFIRM =
            RedisScript.of(
                """
                if redis.call('HGET', KEYS[2], ARGV[1]) == ARGV[2] then
                  redis.call('ZREM', KEYS[1], ARGV[1])
                  redis.call('HDEL', KEYS[2], ARGV[1])
                end
                redis.call('SADD', KEYS[3], ARGV[1])
                return 1
                """.trimIndent(),
                Long::class.java,
            )

        // KEYS: 재고, 예약, 구매자, 토큰 / ARGV: 사용자, 예약 토큰(예약 안 했으면 빈 문자열), DB 품절인가, 기존 주문이 있는가
        private val SETTLE =
            RedisScript.of(
                """
                local removed = 0
                if ARGV[2] ~= '' and redis.call('HGET', KEYS[4], ARGV[1]) == ARGV[2] then
                  removed = redis.call('ZREM', KEYS[2], ARGV[1])
                  redis.call('HDEL', KEYS[4], ARGV[1])
                end
                if ARGV[3] == '1' then
                  redis.call('SET', KEYS[1], '$SOLD_OUT_MARK')
                elseif removed == 1 then
                  local stock = redis.call('GET', KEYS[1])
                  if stock and tonumber(stock) >= 0 then redis.call('INCR', KEYS[1]) end
                end
                if ARGV[4] == '1' then redis.call('SADD', KEYS[3], ARGV[1]) end
                return 1
                """.trimIndent(),
                Long::class.java,
            )

        // 1: 재고를 되돌림, 0: 되돌리지 않음(기록이 없음, 아직 만료 전, 재고 키가 없음, 확정 품절)
        private val RELEASE_EXPIRED =
            RedisScript.of(
                """
                local deadline = redis.call('ZSCORE', KEYS[1], ARGV[1])
                if not deadline or tonumber(deadline) > tonumber(ARGV[2]) then return 0 end
                redis.call('ZREM', KEYS[1], ARGV[1])
                redis.call('HDEL', KEYS[3], ARGV[1])
                local stock = redis.call('GET', KEYS[2])
                if not stock or tonumber(stock) < 0 then return 0 end
                redis.call('INCR', KEYS[2])
                return 1
                """.trimIndent(),
                Long::class.java,
            )
    }
}
