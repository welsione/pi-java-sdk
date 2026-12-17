package welsione.pi.sdk.ai;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * Token usage and derived cost for one model response, ported from pi's {@code Usage}.
 *
 * <p>Costs are catalog-derived estimates unless a provider reports billed cost
 * ({@link Cost#totalFromProvider}). {@code reasoning} and {@code imageOutput} are subsets of
 * {@code output} when the provider reports the breakdown.</p>
 */
public final class Usage {

    public long input;
    public long output;
    public long cacheRead;
    public long cacheWrite;
    /** Subset of {@link #cacheWrite} written with 1h retention (Anthropic only). */
    public Long cacheWrite1h;
    /** Reasoning/thinking tokens, a subset of {@code output}, when reported. */
    public Long reasoning;
    /** Image output tokens, a subset of {@code output}, when reported. */
    public Long imageOutput;
    public long totalTokens;
    public Cost cost = new Cost();

    public Usage() {
    }

    public Usage(long input, long output, long cacheRead, long cacheWrite) {
        this.input = input;
        this.output = output;
        this.cacheRead = cacheRead;
        this.cacheWrite = cacheWrite;
        this.totalTokens = input + output + cacheRead + cacheWrite;
    }

    public static Usage empty() {
        return new Usage();
    }

    /** Recompute {@link #totalTokens} from components (pi computes, never trusts, totals). */
    public Usage recomputeTotal() {
        this.totalTokens = input + output + cacheRead + cacheWrite;
        return this;
    }

    /** Deep copy. */
    public Usage copy() {
        Usage copy = new Usage(input, output, cacheRead, cacheWrite);
        copy.cacheWrite1h = cacheWrite1h;
        copy.reasoning = reasoning;
        copy.imageOutput = imageOutput;
        copy.totalTokens = totalTokens;
        copy.cost = new Cost();
        copy.cost.input = cost.input;
        copy.cost.output = cost.output;
        copy.cost.cacheRead = cost.cacheRead;
        copy.cost.cacheWrite = cost.cacheWrite;
        copy.cost.total = cost.total;
        copy.cost.totalFromProvider = cost.totalFromProvider;
        return copy;
    }

    /** Add another usage's counters in place (pi's {@code combineUsage}). */
    public Usage add(Usage other) {
        if (other == null) {
            return this;
        }
        this.input += other.input;
        this.output += other.output;
        this.cacheRead += other.cacheRead;
        this.cacheWrite += other.cacheWrite;
        this.cost.input += other.cost.input;
        this.cost.output += other.cost.output;
        this.cost.cacheRead += other.cost.cacheRead;
        this.cost.cacheWrite += other.cost.cacheWrite;
        this.cost.total += other.cost.total;
        return recomputeTotal();
    }

    @JsonIgnore
    public long contextTokens() {
        return totalTokens > 0 ? totalTokens : input + output + cacheRead + cacheWrite;
    }

    @Override
    public String toString() {
        return "Usage{input=" + input + ", output=" + output + ", cacheRead=" + cacheRead
                + ", cacheWrite=" + cacheWrite + ", total=" + totalTokens + ", cost=" + cost.total + "}";
    }

    /** Cost breakdown in USD, derived from catalog rates or provider-reported billing. */
    public static final class Cost {
        public double input;
        public double output;
        public double cacheRead;
        public double cacheWrite;
        /** Best available total: provider-reported billed cost when supported, else catalog estimate. */
        public double total;
        /** True when {@link #total} is provider-reported billing rather than a catalog estimate. */
        public Boolean totalFromProvider;

        public Cost() {
        }

        @Override
        public String toString() {
            return String.format("%.6f", total);
        }
    }
}