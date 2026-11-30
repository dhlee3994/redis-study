package me.dhlee.timedeal.order

import org.springframework.http.HttpStatus
import org.springframework.http.ProblemDetail
import org.springframework.http.ResponseEntity
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestHeader
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.server.ResponseStatusException
import java.net.URI
import java.time.Instant

@RestController
class OrderController(
    private val orderService: OrderService,
) {
    @PostMapping("/deals/{dealId}/orders")
    fun place(
        @PathVariable("dealId") dealId: Long,
        @RequestHeader("X-User-Id") userId: Long,
        @RequestBody request: PlaceOrderRequest,
    ): ResponseEntity<*> {
        if (dealId <= 0 || userId <= 0 || request.price <= 0) {
            throw ResponseStatusException(HttpStatus.BAD_REQUEST, "dealId, userId, price는 양수여야합니다.")
        }

        return when (val result = orderService.place(dealId, userId, request.price)) {
            is OrderResult.Created -> {
                ResponseEntity
                    .created(URI.create("/orders/${result.order.id}"))
                    .body(OrderResponse.from(result.order))
            }

            is OrderResult.Existing -> {
                ResponseEntity.ok(OrderResponse.from(result.order))
            }

            is OrderResult.Rejected -> {
                rejected(result.reason)
            }
        }
    }

    private fun rejected(reason: RejectReason): ResponseEntity<ProblemDetail> {
        val status =
            when (reason) {
                RejectReason.DEAL_NOT_FOUND -> HttpStatus.NOT_FOUND

                RejectReason.NOT_IN_PERIOD,
                RejectReason.PRICE_CHANGED,
                RejectReason.SOLD_OUT,
                -> HttpStatus.CONFLICT
            }

        val problem = ProblemDetail.forStatus(status).apply { setProperty("reason", reason.name) }
        return ResponseEntity.of(problem).build()
    }
}

data class PlaceOrderRequest(
    val price: Long,
)

data class OrderResponse(
    val orderId: Long,
    val dealId: Long,
    val paidPrice: Long,
    val orderedAt: Instant,
) {
    companion object {
        fun from(order: Order) = OrderResponse(order.id, order.dealId, order.paidPrice, order.createdAt)
    }
}
