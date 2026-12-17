package welsione.pi.sdk.ai;

/** Cost calculation matching pi-ai's {@code calculateCost}. */
public final class ModelCosts {
    private ModelCosts() {
    }

    public static Usage calculateCost(Model model, Usage usage) {
        if (usage == null) return usage;
        Usage.Cost cost = usage.cost == null ? new Usage.Cost() : usage.cost;
        usage.cost = cost;
        if (model == null || model.cost == null) return usage;
        Model.ModelCost rates = model.cost;
        long longWrite = usage.cacheWrite1h == null ? 0 : usage.cacheWrite1h;
        long shortWrite = usage.cacheWrite - longWrite;
        double imageRate = rates.imageOutput == null ? 0 : rates.imageOutput;
        long imageTokens = rates.imageOutput == null ? 0
                : Math.min(usage.output, usage.imageOutput == null ? usage.output : usage.imageOutput);
        cost.input = (rates.input / 1_000_000.0) * usage.input;
        cost.output = ((rates.output * (usage.output - imageTokens) + imageRate * imageTokens) / 1_000_000.0);
        cost.cacheRead = (rates.cacheRead / 1_000_000.0) * usage.cacheRead;
        cost.cacheWrite = (rates.cacheWrite * shortWrite + rates.input * 2 * longWrite) / 1_000_000.0;
        cost.total = cost.input + cost.output + cost.cacheRead + cost.cacheWrite;
        cost.totalFromProvider = false;
        return usage;
    }
}
