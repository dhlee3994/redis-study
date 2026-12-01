package me.dhlee.timedeal.order

import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.dhlee.timedeal.IntegrationSpec
import me.dhlee.timedeal.deal.DEFAULT_DEAL_PRICE
import me.dhlee.timedeal.deal.TimeDealRepository
import me.dhlee.timedeal.deal.remainingQuantity
import me.dhlee.timedeal.deal.saveOpenDeal
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate

class DealBuyersTest(
    orderService: OrderService,
    timeDealRepository: TimeDealRepository,
    jdbcTemplate: JdbcTemplate,
    redis: StringRedisTemplate,
) : IntegrationSpec({
        fun buyers(dealId: Long) = redis.opsForSet().members("timedeal:deal:$dealId:buyers")

        test("주문이 확정되면 구매자 목록에 기록되고, 재요청은 기존 주문을 받는다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 10)
            val created = orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()

            buyers(dealId) shouldBe setOf("1")
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE)
                .shouldBeInstanceOf<OrderResult.Existing>().order.id shouldBe created.order.id
            jdbcTemplate.remainingQuantity(dealId) shouldBe 9
        }

        test("구매자 목록에 없던 기존 주문도 찾아서 목록에 채운다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 10)
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            redis.delete("timedeal:deal:$dealId:buyers")

            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Existing>()

            buyers(dealId) shouldBe setOf("1")
        }

        test("구매자 목록에 있어도 DB에 주문이 없으면 새 주문을 만든다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 10)
            redis.opsForSet().add("timedeal:deal:$dealId:buyers", "1")

            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            jdbcTemplate.orderCount(dealId) shouldBe 1
        }
    })
