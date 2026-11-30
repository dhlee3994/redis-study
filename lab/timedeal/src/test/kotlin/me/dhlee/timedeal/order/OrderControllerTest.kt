package me.dhlee.timedeal.order

import io.kotest.assertions.assertSoftly
import io.kotest.matchers.shouldBe
import me.dhlee.timedeal.IntegrationSpec
import me.dhlee.timedeal.deal.DEFAULT_DEAL_PRICE
import me.dhlee.timedeal.deal.TimeDealRepository
import me.dhlee.timedeal.deal.remainingQuantity
import me.dhlee.timedeal.deal.saveDeal
import me.dhlee.timedeal.deal.saveOpenDeal
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.queryForObject
import org.springframework.test.web.servlet.ResultActionsDsl
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.context.WebApplicationContext
import java.time.Duration
import java.time.Instant

class OrderControllerTest(
    webApplicationContext: WebApplicationContext,
    timeDealRepository: TimeDealRepository,
    jdbcTemplate: JdbcTemplate,
) : IntegrationSpec({
        val mockMvc = MockMvcBuilders.webAppContextSetup(webApplicationContext).build()

        fun placeOrder(
            dealId: Long,
            userId: Long? = 1L,
            body: String = """{"price": $DEFAULT_DEAL_PRICE}""",
        ): ResultActionsDsl =
            mockMvc.post("/deals/$dealId/orders") {
                userId?.let { header("X-User-Id", it) }
                contentType = MediaType.APPLICATION_JSON
                content = body
            }

        fun orderIdOf(
            dealId: Long,
            userId: Long,
        ): Long = jdbcTemplate.queryForObject<Long>("select id from orders where deal_id = ? and user_id = ?", dealId, userId)!!

        fun ResultActionsDsl.andExpectRejected(
            expectedStatus: Int,
            reason: RejectReason,
        ) = andExpect {
            status { isEqualTo(expectedStatus) }
            content { contentType(MediaType.APPLICATION_PROBLEM_JSON) }
            jsonPath("$.reason") { value(reason.name) }
        }

        test("새 주문이면 201과 Location을 돌려주고 재고를 차감한다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)

            val response = placeOrder(dealId, userId = 1L)

            val orderId = orderIdOf(dealId, userId = 1L)
            response.andExpect {
                status { isCreated() }
                header { string("Location", "/orders/$orderId") }
                jsonPath("$.orderId") { value(orderId) }
                jsonPath("$.paidPrice") { value(DEFAULT_DEAL_PRICE) }
            }
            jdbcTemplate.remainingQuantity(dealId) shouldBe 0
        }

        test("같은 사용자가 다시 요청하면 200과 기존 주문을 돌려주고 재고는 그대로다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 2)
            placeOrder(dealId, userId = 1L)

            val response = placeOrder(dealId, userId = 1L)

            response.andExpect {
                status { isOk() }
                header { doesNotExist("Location") }
                jsonPath("$.orderId") { value(orderIdOf(dealId, userId = 1L)) }
            }
            jdbcTemplate.remainingQuantity(dealId) shouldBe 1
        }

        test("없는 딜이면 404와 DEAL_NOT_FOUND") {
            placeOrder(dealId = Long.MAX_VALUE).andExpectRejected(404, RejectReason.DEAL_NOT_FOUND)
        }

        test("가격이 다르면 409와 PRICE_CHANGED, 재고는 그대로다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)

            placeOrder(dealId, body = """{"price": ${DEFAULT_DEAL_PRICE + 1}}""")
                .andExpectRejected(409, RejectReason.PRICE_CHANGED)

            jdbcTemplate.remainingQuantity(dealId) shouldBe 1
        }

        test("품절이면 409와 SOLD_OUT") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)
            placeOrder(dealId, userId = 1L)

            placeOrder(dealId, userId = 2L).andExpectRejected(409, RejectReason.SOLD_OUT)
        }

        test("판매 기간이 아니면 409와 NOT_IN_PERIOD") {
            val now = Instant.now()
            val dealId = timeDealRepository.saveDeal(1, now.minus(Duration.ofDays(2)), now.minus(Duration.ofDays(1)))

            placeOrder(dealId).andExpectRejected(409, RejectReason.NOT_IN_PERIOD)
        }

        test("가격이 소수면 400이고 주문이 생기지 않는다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)

            placeOrder(dealId, body = """{"price": 10000.5}""").andExpect { status { isBadRequest() } }

            assertSoftly {
                jdbcTemplate.remainingQuantity(dealId) shouldBe 1
                jdbcTemplate.orderCount(dealId) shouldBe 0
            }
        }

        test("X-User-Id 헤더가 없으면 400이고 주문이 생기지 않는다") {
            val dealId = timeDealRepository.saveOpenDeal(totalQuantity = 1)

            placeOrder(dealId, userId = null).andExpect { status { isBadRequest() } }

            jdbcTemplate.orderCount(dealId) shouldBe 0
        }
    })
