package me.dhlee.timedeal.order

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.dhlee.timedeal.IntegrationSpec
import me.dhlee.timedeal.deal.DEFAULT_DEAL_PRICE
import me.dhlee.timedeal.deal.TimeDealRepository
import me.dhlee.timedeal.deal.saveOpenDeal
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant

/**
 * DB에서 확정되지 않은 요청이 Redis를 정리하는 도중에, 같은 사용자의 재시도가 품절을 받으면 안 된다.
 * 정리 직후 같은 사용자의 재시도가 게이트에서 받을 판정을 엿본다(엿보기는 품절 상태에서 Redis를 바꾸지 않는다).
 */
@Import(SettleWindowTest.ProbeConfiguration::class)
class SettleWindowTest(
    orderService: OrderService,
    timeDealRepository: TimeDealRepository,
    jdbcTemplate: JdbcTemplate,
    redis: StringRedisTemplate,
    probe: ProbingStockGate,
) : IntegrationSpec({
        test("같은 사용자의 다른 요청이 마지막 재고를 산 뒤 DB 품절을 받아도, 정리 직후 재시도는 품절을 받지 않는다") {
            val userId = 1L
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            // 예약을 우회한 같은 사용자의 요청이 마지막 재고를 커밋했고, 아직 구매자로 기록하지 못한 상황
            jdbcTemplate.update(
                "insert into orders (deal_id, user_id, paid_price, created_at) values (?, ?, ?, now())",
                dealId,
                userId,
                DEFAULT_DEAL_PRICE,
            )
            jdbcTemplate.update("update time_deals set remaining_quantity = 0 where id = ?", dealId)
            redis.opsForValue().set(DealStockGate.stockKey(dealId), "1")
            probe.watch = dealId to userId

            try {
                orderService.place(dealId, userId, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Existing>()
            } finally {
                probe.watch = null
            }

            // 관찰 자체가 빠지면(null) 실패해야 하므로 기대하는 판정을 정확히 단언한다
            probe.seen shouldBe DealStockGate.Decision.BUYER
        }
    }) {
    class ProbingStockGate(
        redis: StringRedisTemplate,
        timeDealRepository: TimeDealRepository,
    ) : DealStockGate(redis, timeDealRepository) {
        @Volatile
        var watch: Pair<Long, Long>? = null

        @Volatile
        var seen: Decision? = null

        override fun settle(
            dealId: Long,
            userId: Long,
            token: String?,
            soldOut: Boolean,
            hasOrder: Boolean,
        ) {
            super.settle(dealId, userId, token, soldOut, hasOrder)
            if (watch == dealId to userId) seen = reserve(dealId, userId, Instant.now(), "probe")
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class ProbeConfiguration {
        @Bean
        @Primary
        fun probingStockGate(
            redis: StringRedisTemplate,
            timeDealRepository: TimeDealRepository,
        ) = ProbingStockGate(redis, timeDealRepository)
    }
}
