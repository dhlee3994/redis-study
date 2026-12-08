package me.dhlee.timedeal.deal

import org.springframework.data.jpa.repository.Modifying
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository
import org.springframework.data.repository.query.Param
import java.time.Instant

interface TimeDealRepository : CrudRepository<TimeDeal, Long> {
    @Modifying
    @Query(
        """
        update TimeDeal d
        set d.remainingQuantity = d.remainingQuantity - 1
        where d.id = :dealId
          and d.dealPrice = :price
          and d.remainingQuantity > 0
          and d.startAt <= :now
          and d.endAt > :now
        """,
    )
    fun decrementIfOrderable(
        @Param("dealId") dealId: Long,
        @Param("price") price: Long,
        @Param("now") now: Instant,
    ): Int

    @Query("select d.id from TimeDeal d where d.startAt <= :now and d.endAt > :now")
    fun findIdsOpenAt(
        @Param("now") now: Instant,
    ): List<Long>
}
