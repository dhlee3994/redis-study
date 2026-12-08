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

class DealStockGateTest(
    orderService: OrderService,
    timeDealRepository: TimeDealRepository,
    jdbcTemplate: JdbcTemplate,
    redis: StringRedisTemplate,
) : IntegrationSpec({
        fun redisStock(dealId: Long) = redis.opsForValue().get(DealStockGate.stockKey(dealId))

        fun setRedisStock(
            dealId: Long,
            stock: Int,
        ) = redis.opsForValue().set(DealStockGate.stockKey(dealId), stock.toString())

        test("재고 키가 없으면 DB의 남은 수량으로 채운 뒤 차감한다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 10)

            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()

            redisStock(dealId) shouldBe "9"
            jdbcTemplate.remainingQuantity(dealId) shouldBe 9
        }

        test("Redis 재고가 0이면 DB 재고가 남아 있어도 DB를 건드리지 않고 품절로 거절한다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            setRedisStock(dealId, 0)

            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.SOLD_OUT)

            jdbcTemplate.remainingQuantity(dealId) shouldBe 1
            jdbcTemplate.orderCount(dealId) shouldBe 0
        }

        test("DB에서 주문이 거절되면 Redis 예약을 되돌린다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)

            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE + 1) shouldBe OrderResult.Rejected(RejectReason.PRICE_CHANGED)

            redisStock(dealId) shouldBe "1"
        }

        test("Redis 재고가 DB보다 많으면 DB가 품절을 막고 Redis 재고를 확정 품절로 표시한다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            setRedisStock(dealId, 5)

            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.SOLD_OUT)

            redisStock(dealId) shouldBe DealStockGate.SOLD_OUT_MARK
            jdbcTemplate.orderCount(dealId) shouldBe 1
        }

        test("예약을 되돌릴 때 재고 키가 사라졌으면 되살리지 않는다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 10)
            setRedisStock(dealId, 10)
            redis.opsForZSet().add(DealStockGate.reservationsKey(dealId), "1", 0.0)
            redis.opsForHash<String, String>().put(DealStockGate.tokensKey(dealId), "1", "t")
            redis.delete(DealStockGate.stockKey(dealId))

            DealStockGate(redis, timeDealRepository).settle(dealId, 1L, "t", soldOut = false, hasOrder = false)

            redisStock(dealId) shouldBe null
        }
    })
