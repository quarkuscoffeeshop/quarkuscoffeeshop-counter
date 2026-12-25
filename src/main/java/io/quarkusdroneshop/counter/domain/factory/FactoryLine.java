package io.quarkusdroneshop.counter.domain.factory;

import io.quarkus.hibernate.orm.panache.PanacheEntityBase;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Arrays;
import java.util.List;

/**
 * 明細の追跡。イベントは順不同で届き、重複もするので、状態は前にだけ進める。
 * 作り直しでは製造指図番号が変わる。取り下げた番号のイベントは無視する。
 * 各メソッドは、何かが変わったときに true を返す。
 */
@Entity
@Table(name = "factory_line")
public class FactoryLine extends PanacheEntityBase {

    private static final List<String> PROCESSES = Arrays.asList("RETRIEVE", "TRANSPORT", "PROCESS", "SORT");

    @Id
    @Column(name = "line_item_id")
    public String lineItemId;

    @Column(name = "order_id", nullable = false)
    public String orderId;

    @Column(nullable = false)
    public String item;

    @Column(name = "assembly_line", nullable = false)
    public String assemblyLine;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    public LineState state = LineState.RECEIVED;

    public int attempt = 1;

    @Column(name = "work_order_id")
    public String workOrderId;

    @Column(name = "retired_work_orders", length = 2000)
    public String retiredWorkOrders = "";

    public String process;

    @Column(name = "planned_end_at")
    public Instant plannedEndAt;

    public boolean simulated;

    public boolean onPlan(String planWorkOrderId, int planAttempt, Instant plannedEnd) {
        if (state.isTerminal() || planAttempt < attempt || isRetired(planWorkOrderId)) {
            return false;
        }
        boolean changed = false;
        boolean running = state == LineState.IN_PRODUCTION && planWorkOrderId.equals(workOrderId);
        boolean newAttempt = planAttempt > attempt;
        if (newAttempt) {
            attempt = planAttempt;
            changed = adopt(planWorkOrderId);
        } else if (workOrderId == null) {
            changed = adopt(planWorkOrderId);
        }
        if (!planWorkOrderId.equals(workOrderId)) {
            return changed;
        }
        if (!running && (state == LineState.RECEIVED || (state == LineState.REWORK && newAttempt))) {
            state = LineState.PLANNED;
            changed = true;
        }
        if (!plannedEnd.equals(plannedEndAt)) {
            plannedEndAt = plannedEnd;
            changed = true;
        }
        return changed;
    }

    public boolean onProgress(String progressWorkOrderId, String progressProcess, String phase, boolean isSimulated) {
        if (state.isTerminal() || isRetired(progressWorkOrderId)) {
            return false;
        }
        boolean changed = adopt(progressWorkOrderId);
        simulated = isSimulated;
        if ("FAILED".equals(phase)) {
            changed |= state != LineState.REWORK;
            state = LineState.REWORK;
            return changed;
        }
        changed |= state != LineState.IN_PRODUCTION;
        state = LineState.IN_PRODUCTION;
        if (PROCESSES.indexOf(progressProcess) > PROCESSES.indexOf(process)) {
            process = progressProcess;
            changed = true;
        }
        return changed;
    }

    public boolean onResult(String resultWorkOrderId, boolean good, boolean reworkPlanned) {
        if (state.isTerminal() || isRetired(resultWorkOrderId)) {
            return false;
        }
        if (good) {
            state = LineState.COMPLETED;
        } else if (reworkPlanned) {
            adopt(resultWorkOrderId);
            retire(resultWorkOrderId);
            workOrderId = null;
            process = null;
            state = LineState.REWORK;
        } else {
            state = LineState.CANCELLED;
        }
        return true;
    }

    public boolean onRejected() {
        if (state.isTerminal()) {
            return false;
        }
        state = LineState.CANCELLED;
        return true;
    }

    private boolean adopt(String newWorkOrderId) {
        if (newWorkOrderId.equals(workOrderId)) {
            return false;
        }
        if (workOrderId != null) {
            retire(workOrderId);
            process = null;
        }
        workOrderId = newWorkOrderId;
        return true;
    }

    private void retire(String id) {
        retiredWorkOrders = retiredWorkOrders + "," + id + ",";
    }

    private boolean isRetired(String id) {
        return retiredWorkOrders.contains("," + id + ",");
    }
}
