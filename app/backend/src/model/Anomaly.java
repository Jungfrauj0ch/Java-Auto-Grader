package model;

public final class Anomaly {

    private final AnomalyType type;
    private final String detail;
    private final boolean autoFixed;

    public Anomaly(AnomalyType type, String detail, boolean autoFixed) {
        this.type = type;
        this.detail = detail;
        this.autoFixed = autoFixed;
    }

    public AnomalyType type() {
        return type;
    }

    public String detail() {
        return detail;
    }

    public boolean autoFixed() {
        return autoFixed;
    }
}
