package io.quarkusdroneshop.counter.domain.factory;

/** 工場連携で追う明細の状態。COMPLETED と CANCELLED は終了で、変えない。 */
public enum LineState {
    RECEIVED, PLANNED, IN_PRODUCTION, REWORK, COMPLETED, CANCELLED;

    public boolean isTerminal() {
        return this == COMPLETED || this == CANCELLED;
    }
}
