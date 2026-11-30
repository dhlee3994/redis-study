package me.dhlee.timedeal.order

import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

@Table(name = "orders")
@Entity
class Order(
    dealId: Long,
    userId: Long,
    paidPrice: Long,
    createdAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0

    var dealId: Long = dealId
        protected set

    var userId: Long = userId
        protected set

    var paidPrice: Long = paidPrice
        protected set

    var createdAt: Instant = createdAt
        protected set

    companion object {
        const val UNIQUE_DEAL_USER = "uk_orders_deal_user"
    }
}
