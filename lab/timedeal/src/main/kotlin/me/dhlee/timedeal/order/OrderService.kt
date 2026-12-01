package me.dhlee.timedeal.order

import me.dhlee.timedeal.deal.TimeDealRepository
import org.hibernate.exception.ConstraintViolationException
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.Clock
import java.time.Instant
import java.time.temporal.ChronoUnit

@Service
class OrderTransaction(
    private val timeDealRepository: TimeDealRepository,
    private val orderRepository: OrderRepository,
) {
    /**
     * 기본 격리 수준(READ COMMITTED)에 기댄다. 같은 딜 행을 기다린 UPDATE는 앞 트랜잭션이 커밋한 값으로 조건을 다시 평가해
     * 재고가 0이면 0행이 된다. REPEATABLE READ 이상으로 올리면 이 경우가 직렬화 에러로 바뀌어 재시도가 필요해진다.
     *
     * @param requestedAt 요청 처리를 시작할 때 OrderService가 잡은 시각. 기간 판정, 차감 조건, 주문 시각에 같은 값을 쓴다.
     */
    @Transactional
    fun place(
        dealId: Long,
        userId: Long,
        price: Long,
        requestedAt: Instant,
    ): OrderResult {
        if (timeDealRepository.decrementIfOrderable(dealId, price, requestedAt) == 0) {
            return OrderResult.Rejected(reasonForFailedDecrement(dealId, price, requestedAt))
        }

        // 갱신한 딜 행은 트랜잭션 종료까지 잠기므로, 요청 가격을 paidPrice에 저장
        return OrderResult.Created(orderRepository.save(Order(dealId, userId, price, requestedAt)))
    }

    /**
     * 이미 주문했는지 확인은 OrderService가 한다.
     */
    private fun reasonForFailedDecrement(
        dealId: Long,
        price: Long,
        requestedAt: Instant,
    ): RejectReason {
        val deal =
            timeDealRepository.findByIdOrNull(dealId)
                ?: return RejectReason.DEAL_NOT_FOUND

        return when {
            !deal.isOpenAt(requestedAt) -> RejectReason.NOT_IN_PERIOD

            !deal.isSamePrice(price) -> RejectReason.PRICE_CHANGED

            deal.isSoldOut() -> RejectReason.SOLD_OUT

            // 다시 읽는 사이 가격이 요청 가격으로 되돌아간 경우
            else -> RejectReason.PRICE_CHANGED
        }
    }
}

/**
 * 이미 산 사용자는 Redis 구매자 목록으로 먼저 걸러, 재고 차감(딜 행 락) 없이 기존 주문을 돌려준다.
 * 목록에 없으면 DB 경로로 처리한다. 중복 주문 INSERT가 유니크 제약에 걸리면 PostgreSQL 트랜잭션이 실패 상태가 되므로,
 * 주문 트랜잭션이 롤백되어 재고 차감이 되돌아간 뒤 기존 주문을 조회한다.
 * 구매자 목록에는 커밋이 끝난 주문만 기록한다.
 * 처리 시각은 Redis 확인보다 먼저 잡는다. Redis를 기다린 시간이 판매 기간 판정에 끼어들지 않게 하기 위해서다.
 */
@Service
class OrderService(
    private val orderTransaction: OrderTransaction,
    private val orderRepository: OrderRepository,
    private val dealBuyers: DealBuyers,
    private val clock: Clock,
) {
    fun place(
        dealId: Long,
        userId: Long,
        price: Long,
    ): OrderResult {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        if (dealBuyers.contains(dealId, userId)) {
            findExisting(dealId, userId)?.let { return it }
        }

        val result =
            try {
                orderTransaction.place(dealId, userId, price, requestedAt)
            } catch (e: DataIntegrityViolationException) {
                val isDuplicate =
                    generateSequence<Throwable>(e) { it.cause }
                        .filterIsInstance<ConstraintViolationException>()
                        .any { it.constraintName == Order.UNIQUE_DEAL_USER }

                if (isDuplicate) {
                    return findExisting(dealId, userId)
                        ?.also { dealBuyers.add(dealId, userId) }
                        ?: throw IllegalStateException("중복 위반인데 기존 주문 없음", e)
                }

                throw e
            }

        if (result is OrderResult.Created) {
            dealBuyers.add(dealId, userId)
            return result
        }
        return findExisting(dealId, userId)
            ?.also { dealBuyers.add(dealId, userId) }
            ?: result
    }

    private fun findExisting(
        dealId: Long,
        userId: Long,
    ): OrderResult.Existing? =
        orderRepository
            .findByDealIdAndUserId(dealId, userId)
            ?.let { OrderResult.Existing(it) }
}
