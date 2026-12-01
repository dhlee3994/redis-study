package me.dhlee.timedeal.order

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Timer
import org.aspectj.lang.ProceedingJoinPoint
import org.aspectj.lang.annotation.Around
import org.aspectj.lang.annotation.Aspect
import org.springframework.stereotype.Component

/**
 * 주문 결과별 처리 시간(timedeal.order.place{result}).
 * HTTP 상태만으로는 품절·가격 변경·기간 아님(모두 409)을 가를 수 없어 결과로 나눠 잰다.
 */
@Aspect
@Component
class OrderMetricsAspect(
    private val meterRegistry: MeterRegistry,
) {
    @Around("execution(* me.dhlee.timedeal.order.OrderService.place(..))")
    fun timePlace(joinPoint: ProceedingJoinPoint): Any? {
        val sample = Timer.start(meterRegistry)
        var result = "ERROR"
        try {
            return joinPoint.proceed().also { result = resultTag(it as OrderResult) }
        } finally {
            sample.stop(
                Timer
                    .builder("timedeal.order.place")
                    .tag("result", result)
                    .publishPercentileHistogram()
                    .register(meterRegistry),
            )
        }
    }

    private fun resultTag(result: OrderResult): String =
        when (result) {
            is OrderResult.Created -> "CREATED"
            is OrderResult.Existing -> "EXISTING"
            is OrderResult.Rejected -> result.reason.name
        }
}
