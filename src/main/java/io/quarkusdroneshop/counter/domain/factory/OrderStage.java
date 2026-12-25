package io.quarkusdroneshop.counter.domain.factory;

import java.util.List;

/** 注文の段階。明細の状態から決める (request.md の「注文の状態」)。 */
public enum OrderStage {
    RECEIVED, SCHEDULED, IN_PRODUCTION, SHIPPED, DELIVERED, CANCELLED;

    public static OrderStage of(List<LineState> lines) {
        List<LineState> active = lines.stream().filter(s -> s != LineState.CANCELLED).toList();
        if (active.isEmpty()) {
            return CANCELLED;
        }
        if (active.stream().allMatch(s -> s == LineState.COMPLETED)) {
            return SHIPPED;
        }
        // 一部が完了して残りが計画済の場合も、「受付」に戻さず、製造中にする
        if (active.stream().anyMatch(s -> s == LineState.IN_PRODUCTION || s == LineState.REWORK
                || s == LineState.COMPLETED)) {
            return IN_PRODUCTION;
        }
        return active.stream().allMatch(s -> s == LineState.PLANNED) ? SCHEDULED : RECEIVED;
    }
}
