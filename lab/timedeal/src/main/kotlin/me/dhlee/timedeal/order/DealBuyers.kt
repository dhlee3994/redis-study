package me.dhlee.timedeal.order

import org.slf4j.LoggerFactory
import org.springframework.dao.DataAccessException
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.stereotype.Component

/**
 * 딜마다 이미 주문한 사용자 id를 Redis Set에 둔다. 재요청을 DB 재고 차감(딜 행 락) 전에 걸러 내기 위해서다.
 * 조회는 재고 차감과 한 스크립트로 묶기 위해 DealStockGate가 한다.
 *
 * - 주문의 기준은 DB다. 여기 없다고 주문이 없는 것이 아니고(동시 첫 요청, 기록 전 장애),
 *   여기 있어도 DB에서 주문을 찾지 못하면 일반 주문 경로로 보낸다.
 * - 기록에 실패해도 주문은 성공으로 둔다. 중복 방지는 DB 유니크 제약이 맡는다.
 */
@Component
class DealBuyers(
    private val redis: StringRedisTemplate,
) {
    // TODO: revisit - 딜 종료 뒤 키 만료(TTL)를 두지 않아 끝난 딜의 Set이 남는다
    fun add(
        dealId: Long,
        userId: Long,
    ) {
        try {
            redis.opsForSet().add(key(dealId), userId.toString())
        } catch (e: DataAccessException) {
            log.warn("구매자 기록 실패: dealId={}", dealId, e)
        }
    }

    companion object {
        fun key(dealId: Long) = "timedeal:deal:$dealId:buyers"

        private val log = LoggerFactory.getLogger(DealBuyers::class.java)
    }
}
