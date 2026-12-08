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
import java.util.UUID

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
 * DB 앞에서 Redis 재고 게이트(DealStockGate)로 거른다.
 * - 이미 산 사용자는 재고 차감(딜 행 락) 없이 기존 주문을 돌려준다.
 * - Redis 재고가 0이면 DB 커넥션 없이 품절로 거절한다. 이때는 기간·가격 사유보다 품절이 먼저 나간다.
 * - 통과한 요청은 기준선과 같은 DB 경로로 확정한다. 커밋되면 예약 기록을 지우고, 주문이 만들어지지 않으면 예약을 되돌린다(settle).
 *
 * 중복 주문 INSERT가 유니크 제약에 걸리면 PostgreSQL 트랜잭션이 실패 상태가 되므로,
 * 주문 트랜잭션이 롤백되어 재고 차감이 되돌아간 뒤 기존 주문을 조회한다.
 * 구매자 목록에는 커밋이 끝난 주문만 기록한다.
 * 처리 시각은 Redis 확인보다 먼저 잡는다. Redis를 기다린 시간이 판매 기간 판정에 끼어들지 않게 하기 위해서다.
 */
@Service
class OrderService(
    private val orderTransaction: OrderTransaction,
    private val orderRepository: OrderRepository,
    private val dealBuyers: DealBuyers,
    private val stockGate: DealStockGate,
    private val clock: Clock,
) {
    fun place(
        dealId: Long,
        userId: Long,
        price: Long,
    ): OrderResult {
        val requestedAt = clock.instant().truncatedTo(ChronoUnit.MICROS)
        val token = UUID.randomUUID().toString()
        when (stockGate.reserve(dealId, userId, requestedAt, token)) {
            DealStockGate.Decision.SOLD_OUT -> {
                return OrderResult.Rejected(RejectReason.SOLD_OUT)
            }

            DealStockGate.Decision.BUYER -> {
                // 목록에 있는데 DB에 주문이 없으면 예약 없이 DB 경로로 보낸다
                findExisting(dealId, userId)?.let { return it }
                return placeInDb(dealId, userId, price, requestedAt, token = null)
            }

            DealStockGate.Decision.RESERVED -> {
                return placeInDb(dealId, userId, price, requestedAt, token)
            }

            DealStockGate.Decision.BYPASS -> {
                return placeInDb(dealId, userId, price, requestedAt, token = null)
            }
        }
    }

    /**
     * DB에서 이 요청의 주문이 만들어지지 않았으면 기존 주문을 먼저 조회한 뒤, Redis 정리(예약 반환, 확정 품절 표시, 구매자 기록)를
     * 한 번에 한다. 정리를 나눠 하면 그 사이에 온 같은 사용자의 재시도가 기존 주문이 있는데도 품절을 받을 수 있다.
     */
    private fun placeInDb(
        dealId: Long,
        userId: Long,
        price: Long,
        requestedAt: Instant,
        // 예약했으면 그 토큰, 아니면 null
        token: String?,
    ): OrderResult {
        val result =
            try {
                orderTransaction.place(dealId, userId, price, requestedAt)
            } catch (e: DataIntegrityViolationException) {
                val isDuplicate =
                    generateSequence<Throwable>(e) { it.cause }
                        .filterIsInstance<ConstraintViolationException>()
                        .any { it.constraintName == Order.UNIQUE_DEAL_USER }

                if (isDuplicate) {
                    val existing = findExisting(dealId, userId)
                    stockGate.settle(dealId, userId, token, soldOut = false, hasOrder = existing != null)
                    return existing ?: throw IllegalStateException("중복 위반인데 기존 주문 없음", e)
                }

                stockGate.settle(dealId, userId, token, soldOut = false, hasOrder = false)
                throw e
            } catch (e: Exception) {
                stockGate.settle(dealId, userId, token, soldOut = false, hasOrder = false)
                throw e
            }

        if (result is OrderResult.Created) {
            // 예약했다면 예약 기록 삭제와 구매자 기록을 한 번에 한다
            if (token != null) stockGate.confirm(dealId, userId, token) else dealBuyers.add(dealId, userId)
            return result
        }

        val existing = findExisting(dealId, userId)
        val soldOut = result is OrderResult.Rejected && result.reason == RejectReason.SOLD_OUT
        stockGate.settle(dealId, userId, token, soldOut, hasOrder = existing != null)
        return existing ?: result
    }

    private fun findExisting(
        dealId: Long,
        userId: Long,
    ): OrderResult.Existing? =
        orderRepository
            .findByDealIdAndUserId(dealId, userId)
            ?.let { OrderResult.Existing(it) }
}
