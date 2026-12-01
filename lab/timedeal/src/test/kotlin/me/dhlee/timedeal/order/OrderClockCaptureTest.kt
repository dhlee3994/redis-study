package me.dhlee.timedeal.order

import io.kotest.matchers.types.shouldBeInstanceOf
import me.dhlee.timedeal.IntegrationSpec
import me.dhlee.timedeal.TestClock
import me.dhlee.timedeal.deal.DEFAULT_DEAL_PRICE
import me.dhlee.timedeal.deal.TimeDealRepository
import me.dhlee.timedeal.deal.saveDeal
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.data.redis.core.StringRedisTemplate
import java.time.Duration
import java.time.Instant

/**
 * 구매자 목록 조회(Redis)를 기다리는 사이 시계가 판매 종료 시각을 넘겨도, 처리 시각은 요청 처리를 시작할 때 잡은 값이어야 한다.
 */
@Import(OrderClockCaptureTest.SlowBuyersConfiguration::class)
class OrderClockCaptureTest(
    orderService: OrderService,
    timeDealRepository: TimeDealRepository,
    clock: TestClock,
    slowBuyers: OrderClockCaptureTest.SlowDealBuyers,
) : IntegrationSpec({
        test("Redis 조회 중 종료 시각이 지나도 시작 시점이 기간 안이면 주문이 성공한다") {
            val startAt = Instant.parse("2030-01-01T00:00:00Z")
            val endAt = Instant.parse("2030-01-01T01:00:00Z")
            val dealId = timeDealRepository.saveDeal(totalQuantity = 1, startAt = startAt, endAt = endAt)
            clock.fixAt(endAt.minus(Duration.ofMillis(1)))
            slowBuyers.clockAfterLookup = endAt

            try {
                orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            } finally {
                slowBuyers.clockAfterLookup = null
            }
        }
    }) {
    /** 조회가 끝난 시점에 시계를 옮겨 Redis 대기를 흉내 낸다. */
    class SlowDealBuyers(
        redis: StringRedisTemplate,
        private val clock: TestClock,
    ) : DealBuyers(redis) {
        @Volatile
        var clockAfterLookup: Instant? = null

        override fun contains(
            dealId: Long,
            userId: Long,
        ): Boolean = super.contains(dealId, userId).also { clockAfterLookup?.let(clock::fixAt) }
    }

    @TestConfiguration(proxyBeanMethods = false)
    class SlowBuyersConfiguration {
        @Bean
        @Primary
        fun slowDealBuyers(
            redis: StringRedisTemplate,
            clock: TestClock,
        ) = SlowDealBuyers(redis, clock)
    }
}
