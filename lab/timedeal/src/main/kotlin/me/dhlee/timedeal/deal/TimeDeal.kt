package me.dhlee.timedeal.deal

import jakarta.persistence.Column
import jakarta.persistence.Entity
import jakarta.persistence.GeneratedValue
import jakarta.persistence.GenerationType
import jakarta.persistence.Id
import jakarta.persistence.Table
import java.time.Instant

@Table(name = "time_deals")
@Entity
class TimeDeal(
    productId: Long,
    dealPrice: Long,
    totalQuantity: Int,
    startAt: Instant,
    endAt: Instant,
) {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    val id: Long = 0

    var productId: Long = productId
        protected set

    var dealPrice: Long = dealPrice
        protected set

    var totalQuantity: Int = totalQuantity
        protected set

    // 변경 감지가 차감된 재고를 덮어쓰지 못하게 막는다
    @Column(updatable = false)
    var remainingQuantity: Int = totalQuantity
        protected set

    var startAt: Instant = startAt
        protected set

    var endAt: Instant = endAt
        protected set

    fun isOpenAt(now: Instant): Boolean = !now.isBefore(startAt) && now.isBefore(endAt)

    fun isSamePrice(price: Long): Boolean = dealPrice == price

    fun isSoldOut(): Boolean = remainingQuantity == 0
}
