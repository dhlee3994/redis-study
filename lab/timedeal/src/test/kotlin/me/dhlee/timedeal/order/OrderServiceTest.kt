package me.dhlee.timedeal.order

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.dhlee.timedeal.IntegrationSpec
import me.dhlee.timedeal.TestClock
import me.dhlee.timedeal.deal.DEFAULT_DEAL_PRICE
import me.dhlee.timedeal.deal.TimeDealRepository
import me.dhlee.timedeal.deal.remainingQuantity
import me.dhlee.timedeal.deal.saveDeal
import me.dhlee.timedeal.deal.saveOpenDeal
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.Instant

class OrderServiceTest(
    orderService: OrderService,
    timeDealRepository: TimeDealRepository,
    jdbcTemplate: JdbcTemplate,
    clock: TestClock,
) : IntegrationSpec({
        test("품절 뒤 이미 산 사용자가 다시 요청하면 기존 주문을 돌려준다") {
            val userId = 1L
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            val created = orderService.place(dealId, userId, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            jdbcTemplate.remainingQuantity(dealId) shouldBe 0

            val result = orderService.place(dealId, userId, DEFAULT_DEAL_PRICE)

            result.shouldBeInstanceOf<OrderResult.Existing>().order.id shouldBe created.order.id
        }

        test("요청 가격이 현재 딜 가격과 다르면 가격 변경으로 거절하고 재고를 건드리지 않는다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)

            val result = orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE + 1)

            result shouldBe OrderResult.Rejected(RejectReason.PRICE_CHANGED)
            jdbcTemplate.remainingQuantity(dealId) shouldBe 1
        }

        context("판매 기간 경계") {
            // DB(timestamp(6))와 같은 마이크로초 단위의 경계. 처리 시각은 이보다 200ns 어긋나게 고정한다.
            val startAt = Instant.parse("2030-01-01T00:00:00Z")
            val endAt = Instant.parse("2030-01-01T01:00:00Z")
            val nanos200 = Duration.ofNanos(200)

            test("시작 200ns 전에는 기간 아님으로 거절한다") {
                val dealId = timeDealRepository.saveDeal(totalQuantity = 1, startAt = startAt, endAt = endAt)
                clock.fixAt(startAt.minus(nanos200))

                orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.NOT_IN_PERIOD)
            }

            test("시작 시각에는 주문이 성공한다") {
                val dealId = timeDealRepository.saveDeal(totalQuantity = 1, startAt = startAt, endAt = endAt)
                clock.fixAt(startAt)

                orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            }

            test("종료 200ns 전에는 주문이 성공한다") {
                val dealId = timeDealRepository.saveDeal(totalQuantity = 1, startAt = startAt, endAt = endAt)
                clock.fixAt(endAt.minus(nanos200))

                orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            }

            test("종료 시각에는 기간 아님으로 거절한다") {
                val dealId = timeDealRepository.saveDeal(totalQuantity = 1, startAt = startAt, endAt = endAt)
                clock.fixAt(endAt)

                orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.NOT_IN_PERIOD)
            }
        }
    })
