package me.dhlee.timedeal.order

import io.kotest.assertions.assertSoftly
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.ints.shouldBeInRange
import io.kotest.matchers.shouldBe
import me.dhlee.timedeal.IntegrationSpec
import me.dhlee.timedeal.deal.DEFAULT_DEAL_PRICE
import me.dhlee.timedeal.deal.TimeDealRepository
import me.dhlee.timedeal.deal.remainingQuantity
import me.dhlee.timedeal.deal.saveOpenDeal
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class OrderConcurrencyTest(
    orderService: OrderService,
    timeDealRepository: TimeDealRepository,
    jdbcTemplate: JdbcTemplate,
    redis: StringRedisTemplate,
) : IntegrationSpec({
        fun redisStock(dealId: Long) = redis.opsForValue().get(DealStockGate.stockKey(dealId))?.toInt()

        fun placeOrdersConcurrently(
            userIds: List<Long>,
            dealId: Long,
        ): List<OrderResult> {
            val ready = CountDownLatch(userIds.size)
            val start = CountDownLatch(1)
            val executor = Executors.newFixedThreadPool(userIds.size)

            // use { }가 부르는 close()는 작업이 남아 있으면 실패 보고가 지연될 수 있으므로
            // shutdownNow()로 기다리지 않고 대기 중인 스레드를 인터럽트
            try {
                val futures =
                    userIds.map { userId ->
                        executor.submit<OrderResult> {
                            ready.countDown()
                            start.await()
                            orderService.place(dealId, userId, DEFAULT_DEAL_PRICE)
                        }
                    }
                check(ready.await(10, TimeUnit.SECONDS)) { "작업자 준비 시간 초과 (미준비 ${ready.count}명)" }
                start.countDown()
                return futures.map { it.get(30, TimeUnit.SECONDS) }
            } finally {
                executor.shutdownNow()
            }
        }

        test("서로 다른 사용자가 재고보다 많이 몰려도 재고만큼만 판매된다") {
            val stock = 10
            val requestCount = 100
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = stock)

            val results = placeOrdersConcurrently((1L..requestCount).toList(), dealId)

            assertSoftly {
                results.filterIsInstance<OrderResult.Created>() shouldHaveSize stock
                results.filterIsInstance<OrderResult.Rejected>().map { it.reason } shouldBe
                    List(requestCount - stock) { RejectReason.SOLD_OUT }
                jdbcTemplate.remainingQuantity(dealId) shouldBe 0
                jdbcTemplate.orderCount(dealId) shouldBe stock
                redisStock(dealId) shouldBe 0
            }
        }

        test("같은 사용자가 동시에 여러 번 요청해도 주문은 하나이고 나머지는 기존 주문을 받는다") {
            val stock = 100
            val requestCount = 10
            val userId = 1L
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = stock)

            val results = placeOrdersConcurrently(List(requestCount) { userId }, dealId)

            val created = results.filterIsInstance<OrderResult.Created>()
            val existing = results.filterIsInstance<OrderResult.Existing>()
            assertSoftly {
                created shouldHaveSize 1
                existing shouldHaveSize requestCount - 1
                existing.map { it.order.id }.toSet() shouldBe created.map { it.order.id }.toSet()
                jdbcTemplate.remainingQuantity(dealId) shouldBe stock - 1
                jdbcTemplate.orderCount(dealId) shouldBe 1
                // 예약 없이 우회한 요청이 먼저 주문을 만들고 예약한 요청이 되돌리면 Redis가 DB보다 1 많을 수 있다.
                // 많은 쪽은 DB 조건부 차감이 막으므로 안전하다. 적으면 안 된다.
                redisStock(dealId)!! shouldBeInRange (stock - 1)..stock
            }
        }
    })
