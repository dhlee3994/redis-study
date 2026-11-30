package me.dhlee.timedeal.order

import org.springframework.data.repository.CrudRepository

interface OrderRepository : CrudRepository<Order, Long> {
    fun findByDealIdAndUserId(
        dealId: Long,
        userId: Long,
    ): Order?
}
