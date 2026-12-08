package me.dhlee.timedeal.order

import io.kotest.matchers.ints.shouldBeLessThanOrEqual
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import me.dhlee.timedeal.IntegrationSpec
import me.dhlee.timedeal.TestClock
import me.dhlee.timedeal.deal.DEFAULT_DEAL_PRICE
import me.dhlee.timedeal.deal.TimeDealRepository
import me.dhlee.timedeal.deal.remainingQuantity
import me.dhlee.timedeal.deal.saveOpenDeal
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Duration
import java.time.Instant

/**
 * 대사는 판매 중인 모든 딜을 보므로, 다른 테스트가 남긴 예약도 함께 회수한다. 그래서 회수 건수 대신 이 테스트 딜의 상태를 본다.
 *
 * 예약한 뒤 DB 확정도 되돌리기도 못 하고 앱이 죽으면 Redis 재고가 DB보다 적게 남는다.
 * 앱이 죽는 것은 예약만 하고 그 뒤를 진행하지 않는 것으로 흉내 낸다. 예약 기한은 기본값(10초)이다.
 */
class StockLeakTest(
    orderService: OrderService,
    stockGate: DealStockGate,
    reconciler: StockReconciler,
    timeDealRepository: TimeDealRepository,
    jdbcTemplate: JdbcTemplate,
    redis: StringRedisTemplate,
    clock: TestClock,
) : IntegrationSpec({
        fun redisStock(dealId: Long) = redis.opsForValue().get(DealStockGate.stockKey(dealId))

        fun reservations(dealId: Long) = redis.opsForZSet().range(DealStockGate.reservationsKey(dealId), 0, -1)

        val afterTtl = Duration.ofSeconds(11)

        test("예약 뒤 앱이 죽으면 DB에 재고가 남아도 품절로 거절된다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            stockGate.reserve(dealId, 1L, Instant.now(), "t") shouldBe DealStockGate.Decision.RESERVED

            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.SOLD_OUT)
            jdbcTemplate.remainingQuantity(dealId) shouldBe 1
        }

        test("기한이 지난 예약을 대사가 회수하면 남은 재고를 다시 판다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            stockGate.reserve(dealId, 1L, now, "t") shouldBe DealStockGate.Decision.RESERVED
            clock.fixAt(now.plus(afterTtl))

            reconciler.reconcile()

            redisStock(dealId) shouldBe "1"
            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
        }

        test("기한 전의 예약은 진행 중일 수 있으므로 회수하지 않는다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            stockGate.reserve(dealId, 1L, now, "t") shouldBe DealStockGate.Decision.RESERVED
            clock.fixAt(now.plusSeconds(9))

            reconciler.reconcile()

            redisStock(dealId) shouldBe "0"
            reservations(dealId) shouldBe setOf("1")
        }

        test("주문은 커밋됐는데 예약 기록이 남았으면 재고를 되돌리고, 초과 판매는 DB가 막는다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            // 확정 기록(ZREM)이 실패한 상황
            redis.opsForZSet().add(DealStockGate.reservationsKey(dealId), "1", now.toEpochMilli().toDouble())
            clock.fixAt(now.plus(afterTtl))

            reconciler.reconcile()

            redisStock(dealId) shouldBe "1"
            reservations(dealId) shouldBe emptySet()
            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.SOLD_OUT)
            jdbcTemplate.orderCount(dealId) shouldBe 1
            redisStock(dealId) shouldBe DealStockGate.SOLD_OUT_MARK
        }

        test("대사가 목록을 읽은 뒤 같은 사용자가 새로 예약했으면 그 예약은 회수하지 않는다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 2)
            stockGate.reserve(dealId, 1L, now, "t") shouldBe DealStockGate.Decision.RESERVED

            // 만료 목록에서 읽은 사용자지만, 지금 기록의 기한은 아직 지나지 않았다
            stockGate.releaseExpired(dealId, 1L, now.plusSeconds(1)) shouldBe false

            redisStock(dealId) shouldBe "1"
            reservations(dealId) shouldBe setOf("1")
        }

        test("대사가 회수한 예약을 요청이 뒤늦게 되돌려도 재고는 한 번만 늘어난다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            stockGate.reserve(dealId, 1L, now, "t") shouldBe DealStockGate.Decision.RESERVED
            clock.fixAt(now.plus(afterTtl))
            reconciler.reconcile()
            redisStock(dealId) shouldBe "1"

            stockGate.settle(dealId, 1L, "t", soldOut = false, hasOrder = false)

            redisStock(dealId) shouldBe "1"
        }
    
        test("과거 주문이 있는 사용자의 예약이 버려지면 이번 예약으로 보지 않고 재고를 되돌린다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 2)
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            // 구매자 기록이 유실돼 같은 사용자가 남은 재고를 예약한 뒤 앱이 죽은 상황
            redis.delete(DealBuyers.key(dealId))
            stockGate.reserve(dealId, 1L, now.plusSeconds(1), "t") shouldBe DealStockGate.Decision.RESERVED
            clock.fixAt(now.plusSeconds(1).plus(afterTtl))

            reconciler.reconcile()

            redisStock(dealId) shouldBe "1"
            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
        }

        test("DB가 품절을 확정한 뒤에는 그 요청의 예약을 대사가 회수해도 Redis 재고가 늘지 않는다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            // Redis 재고가 DB보다 많아진 상황(앞선 회수, 장애 중 우회 등)
            redis.opsForValue().set(DealStockGate.stockKey(dealId), "1")
            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.SOLD_OUT)
            clock.fixAt(now.plus(afterTtl).plusSeconds(1))

            reconciler.reconcile()

            // 늘어나면 다음 요청이 DB까지 가서야 품절을 확인한다
            redisStock(dealId)!!.toInt() shouldBeLessThanOrEqual 0
            reservations(dealId) shouldBe emptySet()
        }

        test("DB가 품절을 확정한 뒤 늦게 도착한 예약 되돌리기는 Redis 재고를 늘리지 않는다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            redis.opsForValue().set(DealStockGate.stockKey(dealId), "1")
            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE) shouldBe OrderResult.Rejected(RejectReason.SOLD_OUT)
            // 품절 확정 전에 예약했던 다른 요청이 이제 되돌리는 상황
            redis.opsForZSet().add(DealStockGate.reservationsKey(dealId), "9", 0.0)
            redis.opsForHash<String, String>().put(DealStockGate.tokensKey(dealId), "9", "t9")

            stockGate.settle(dealId, 9L, "t9", soldOut = false, hasOrder = false)

            redisStock(dealId)!!.toInt() shouldBeLessThanOrEqual 0
        }
    
        test("과거 주문과 재요청 예약이 같은 밀리초에 있어도 과거 주문을 이번 확정으로 보지 않는다") {
            val base = Instant.now().truncatedTo(java.time.temporal.ChronoUnit.MILLIS)
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 2)
            clock.fixAt(base.plusNanos(100_000))
            orderService.place(dealId, 1L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
            // 구매자 기록이 유실된 뒤 같은 밀리초 안에 재요청이 예약하고 앱이 죽은 상황
            redis.delete(DealBuyers.key(dealId))
            stockGate.reserve(dealId, 1L, base.plusNanos(900_000), "t") shouldBe DealStockGate.Decision.RESERVED
            clock.fixAt(base.plus(afterTtl))

            reconciler.reconcile()

            redisStock(dealId) shouldBe "1"
        }
    
        test("Redis 키가 유실된 뒤 늦게 도착한 확정이 같은 사용자의 새 예약을 지우지 않는다") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 2)
            // A: 예약하고 DB에 커밋했지만 아직 확정 기록을 하지 못했다
            stockGate.reserve(dealId, 1L, now, "A") shouldBe DealStockGate.Decision.RESERVED
            jdbcTemplate.update(
                "insert into orders (deal_id, user_id, paid_price, created_at) values (?, ?, ?, now())",
                dealId,
                1L,
                DEFAULT_DEAL_PRICE,
            )
            jdbcTemplate.update("update time_deals set remaining_quantity = remaining_quantity - 1 where id = ?", dealId)
            // Redis 키 유실
            redis.delete(
                listOf(
                    DealStockGate.stockKey(dealId),
                    DealStockGate.reservationsKey(dealId),
                    DealStockGate.tokensKey(dealId),
                    DealBuyers.key(dealId),
                ),
            )
            // B: 같은 사용자의 재요청이 DB 남은 수량(1)으로 재고를 다시 채우고 예약한 뒤 앱이 죽는다
            stockGate.reserve(dealId, 1L, now, "B") shouldBe DealStockGate.Decision.RESERVED
            // A의 확정이 늦게 도착한다
            stockGate.confirm(dealId, 1L, "A")
            clock.fixAt(now.plus(afterTtl))

            reconciler.reconcile()

            redisStock(dealId) shouldBe "1"
            orderService.place(dealId, 2L, DEFAULT_DEAL_PRICE).shouldBeInstanceOf<OrderResult.Created>()
        }
    })
