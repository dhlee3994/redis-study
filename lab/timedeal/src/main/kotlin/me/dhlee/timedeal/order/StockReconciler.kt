package me.dhlee.timedeal.order

import me.dhlee.timedeal.deal.TimeDealRepository
import org.slf4j.LoggerFactory
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Configuration
import org.springframework.dao.DataAccessException
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Component
import java.time.Clock

/**
 * 기한이 지난 Redis 재고 예약을 회수한다. 예약한 요청이 확정도 정리도 못 하고 끝나면(앱 종료, Redis 일시 실패)
 * Redis 재고가 DB보다 적게 남아, DB에 남은 재고를 끝까지 못 팔기 때문이다.
 *
 * - DB의 주문은 보지 않고 항상 재고를 되돌린다. 어느 주문이 이 예약에서 만들어졌는지는 시각으로도 가를 수 없기 때문이다.
 *   이미 커밋된 예약을 되돌리면 Redis 재고가 DB보다 많아질 뿐이고, 초과 판매는 DB 조건부 차감이 막는다.
 *   대가로 몇몇 요청이 DB까지 가서야 품절을 확인한다.
 * - 되돌릴 때 스크립트 안에서 지금 기록도 만료됐는지 다시 본다. 목록을 읽은 뒤 같은 사용자가 새로 예약했을 수 있기 때문이다.
 * - 구매자 목록은 복구하지 않는다. 확정 기록에 실패한 구매자는 그 뒤 재시도에서 품절을 받을 수 있다.
 * - 판매 중인 딜만 본다. 끝난 딜의 재고는 더 팔지 않으므로 맞출 이유가 없다.
 */
@Component
class StockReconciler(
    private val stockGate: DealStockGate,
    private val timeDealRepository: TimeDealRepository,
    private val clock: Clock,
) {
    /** @return 재고를 되돌린 예약 수 */
    fun reconcile(): Int {
        val now = clock.instant()
        var released = 0
        for (dealId in timeDealRepository.findIdsOpenAt(now)) {
            try {
                for (userId in stockGate.expiredReservations(dealId, now, BATCH)) {
                    if (stockGate.releaseExpired(dealId, userId, now)) {
                        released++
                        log.info("기한 지난 예약 회수: dealId={}, userId={}", dealId, userId)
                    }
                }
            } catch (e: DataAccessException) {
                log.warn("예약 대사 실패: dealId={}", dealId, e)
            }
        }
        return released
    }

    companion object {
        private val log = LoggerFactory.getLogger(StockReconciler::class.java)

        // 한 번에 딜마다 이만큼만 본다. 남은 것은 다음 주기에 본다.
        private const val BATCH = 100L
    }
}

/** 테스트는 대사를 직접 부르므로 timedeal.reconcile.enabled=false로 끈다. */
@Configuration
@EnableScheduling
@ConditionalOnProperty("timedeal.reconcile.enabled", matchIfMissing = true)
class StockReconcileSchedule(
    private val reconciler: StockReconciler,
) {
    // TODO: revisit - 앱 인스턴스가 여럿이면 모두 같은 예약을 본다. 회수는 기록을 지운 쪽만 하므로 중복 회수는 없지만 일이 겹친다.
    @Scheduled(fixedDelayString = "\${timedeal.reconcile.interval:5s}")
    fun run() {
        reconciler.reconcile()
    }
}
