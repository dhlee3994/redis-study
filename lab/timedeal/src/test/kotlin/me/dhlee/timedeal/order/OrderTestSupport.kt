package me.dhlee.timedeal.order

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.queryForObject

fun JdbcTemplate.orderCount(dealId: Long): Int = queryForObject<Int>("select count(*) from orders where deal_id = ?", dealId)!!
