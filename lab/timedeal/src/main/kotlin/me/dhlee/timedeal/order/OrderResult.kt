package me.dhlee.timedeal.order

enum class RejectReason { DEAL_NOT_FOUND, NOT_IN_PERIOD, PRICE_CHANGED, SOLD_OUT }

sealed interface OrderResult {
    data class Created(
        val order: Order,
    ) : OrderResult

    data class Existing(
        val order: Order,
    ) : OrderResult

    data class Rejected(
        val reason: RejectReason,
    ) : OrderResult
}
