package me.dhlee.timedeal.deal

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.queryForObject
import java.time.Duration
import java.time.Instant

const val DEFAULT_DEAL_PRICE = 10_000L

fun TimeDealRepository.saveOpenDeal(
    totalQuantity: Int,
    dealPrice: Long = DEFAULT_DEAL_PRICE,
): Long {
    val now = Instant.now()
    return saveDeal(totalQuantity, now.minus(Duration.ofDays(1)), now.plus(Duration.ofDays(1)), dealPrice)
}

fun TimeDealRepository.saveDeal(
    totalQuantity: Int,
    startAt: Instant,
    endAt: Instant,
    dealPrice: Long = DEFAULT_DEAL_PRICE,
): Long {
    val deal =
        TimeDeal(
            productId = 1L,
            dealPrice = dealPrice,
            totalQuantity = totalQuantity,
            startAt = startAt,
            endAt = endAt,
        )
    return save(deal).id
}

fun JdbcTemplate.remainingQuantity(dealId: Long): Int =
    queryForObject<Int>("select remaining_quantity from time_deals where id = ?", dealId)!!
