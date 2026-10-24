---
title: "Quantiles and reservoir sampling"
subtitle: "Get percentiles and samples from streams without keeping every value, and read their error guarantees correctly."
description: "Understand quantile sketch error as rank error rather than value error, why per-partition percentiles cannot be averaged, what t-digest does and does not promise, and how uniform reservoir sampling differs from a quantile sketch."
readingTime: "10 min"
---

Percentiles such as p99 latency need the sorted distribution, and a stream is too large to sort. Two common tools shrink the data: a **quantile sketch** and a **reservoir sample**. They answer different questions.

## Quantile sketches: error is in rank

The **rank** of a value is the share of items at or below it. A quantile sketch returns a value whose rank is close to the rank you asked for, and its error bound is stated on rank. DataSketches puts it plainly: a 1% rank error at the median means the answer has a true rank between 0.49 and 0.51, and says nothing about how far apart those two values are.[^ds1]

**Ties need a convention.** With repeated values, "the rank of a value" is not one number. If all 100 requests took 100 ms, the share at or below 100 ms is 1.0 and the share strictly below is 0, yet 100 ms is a correct median. So a value's rank is really an interval, from the share strictly below it to the share at or below it, and an answer is acceptable when the target rank falls close to that interval. DataSketches exposes this as a search criterion: inclusive ("at or below", the default) or exclusive.[^ds1] The worked cases below use continuous data with no heavy ties, where that interval has almost no width. With heavily rounded values, such as latencies in whole milliseconds, use the interval reading.

The KLL paper states the same kind of promise. An ε-approximate quantile sketch gives ranks within `ε·n` of the truth with probability at least `1 − δ`.[^kll1] DataSketches documents the KLL sketch at about 1.65% normalized rank error for `K = 200`, at 99% confidence, independent of the rank asked for.[^ds2]

The next table uses a skewed illustrative distribution, lognormal with 100,000 samples. It shows why rank error is not value error.

| Question | Rank band | Value range in the band |
| --- | --- | --- |
| Median | 0.49 to 0.51 | 19.6 to 20.8 |
| Near p99 | 0.98 to 0.995 | 238.0 to 447.7 |
| Maximum | 1.00 | 11,048.9 |

The same 1-point rank error is small near the median and large in the tail. If a service-level objective is about tail latency, check the tail ranks and the value range they imply. See [Latency, throughput, and percentiles](/system/learn/latency-throughput-and-percentiles/).

### Merging partitions

Averaging per-partition p99 values is not the p99 of the combined data. In the same illustrative test, two partitions with different shapes had p99 values whose average was 268.7, while the p99 of the merged data was 282.3. A mergeable quantile sketch merges the summaries and then queries the result. This is the case the sketch families are designed for.[^ds1]

### t-digest

A **t-digest** keeps clusters of nearby values, like a one-dimensional k-means. A scale function forces clusters near the extremes to be small, sometimes a single sample, so the tails are described in finer detail than the middle.[^td1] The authors claim that this gives accuracy that is relative rather than absolute, and that digests can be combined; the README makes similar claims.[^td2] Those are author claims, and this lesson does not derive a tail guarantee from them. The paper itself says that merged digests lose strict ordering, which "makes it difficult to compute rigorous error bounds," although in practice merged digests still gave accurate estimates in its tests.[^td1] DataSketches is more cautious: it calls the t-digest empirical, with no mathematical basis for estimating its error, with results that depend on the input data, interpolated rather than observed values, and numeric data only.[^ds3] Treat accuracy as something to test with your own distribution and compression setting. Do not assume a universal bound.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/streams/quantiles-and-reservoir-sampling.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/streams/quantiles-and-reservoir-sampling.svg" width="960" height="540" loading="lazy" alt="Top: a sorted value axis with a narrow rank band around the median mapping to a narrow value range, and a narrow rank band in the tail mapping to a wide value range. Bottom: two partition reservoirs, A with 900 items and B with 100 items, merged by a naive half-and-half pick versus a pick weighted by population." />
  </a>
  <figcaption>Top: equal rank bands can cover very different value ranges. Bottom: merging two reservoirs needs the sizes of the populations.</figcaption>
</figure>

## Reservoir sampling: a sample, not a sketch

A **reservoir sample** keeps `k` items such that every item seen so far is equally likely to be in the sample. Vitter's Algorithm R fills the reservoir with the first `k` items. Then item number `t + 1` is kept with probability `k/(t + 1)`, replacing a random current member.[^v1] The stream length need not be known ahead of time.

In an illustrative check with `k/N = 0.25`, observed inclusion rates were all near 0.25, between 0.2463 and 0.2536.

A uniform sample answers different questions from a quantile sketch. You can compute a mean, look at example records, or estimate a share.

A sample does support quantile estimates, with statistical bounds. The share of sampled items at or below a fixed value estimates the true share, and Hoeffding's inequality bounds the chance that it is off by more than ε by `2e^(−2kε²)`; his paper shows the same bounds hold for sampling without replacement.[^hoef] For all values at once, the Dvoretzky–Kiefer–Wolfowitz (DKW) inequality gives the same form for independent, identically distributed draws.[^dkw] Solving `2e^(−2kε²) ≤ δ` gives `k ≥ ln(2/δ) / (2ε²)`, so `ε = 0.05` and `δ = 0.01` need `k = 1,060`, whatever the stream length. In an illustrative check (a 200,000-value lognormal population, 300 samples of 1,060 drawn without replacement), the largest gap between the sample's and the population's share on a 4,000-point grid was 0.048, and none exceeded 0.05.

So the difference from a quantile sketch is cost and tails, not whether a guarantee exists. In this bound the additive rank error `ε` shrinks as `1/√k`, so ten times less error needs a hundred times more items. A sketch such as KLL is built to give a stated rank error from a smaller summary; this lesson does not derive an exact space comparison. A uniform sample is also thin in the tail: with `k = 1,060`, the expected number of sampled items above the true p99.9 is 1.06, and the chance that none is above it is 0.346 (`0.999^1,060`). In the same illustrative test the sampled p99.9 ranged from 93.6 to 152.3 (5th to 95th percentile of 300 samples) around a true 126.3, while the sampled median ranged from 19.38 to 20.83 around 20.12. A rank error of ±0.05 around 0.999 spans ranks 0.949 to 1.

### Merging reservoirs needs weights

Suppose partition A saw 900 items and B saw 100, each with a 10-item reservoir. Taking 5 items from each gives a combined sample where B is half, but B is only 10% of the population. In the illustrative test the naive merge drew 0.500 of its items from A, while the true share is 0.9. A merge that weights by items seen gave 0.901.

DataSketches' union weights by reservoir size and total items seen. Its documentation says that one reservoir fed the whole stream makes every element equally likely to be selected and also makes all permutations of the input equally likely, but that after a union only "each element is equally likely" is guaranteed, and the permutation guarantee no longer applies.[^ds4] Fixed-size sampling without replacement already has dependent inclusion events, since keeping one item uses a slot that another could have taken, so this lesson never claims that items are chosen independently.

| Need | Use |
| --- | --- |
| Percentiles with a stated rank error, small summary | KLL or similar quantile sketch |
| Tail percentiles, tested on your data | t-digest, with its caveats |
| Uniform example records, means, or coarse rank estimates | Reservoir sample, with a thin tail |
| Exact answer | Keep the data and sort it |

<details class="knowledge-check">
<summary>Knowledge check: a service reports p99 = 300 ms from a sketch with 0.5% rank error. A teammate says the real p99 is within 0.5% of 300 ms. What is wrong? Assume the latencies are spread out, with no heavy ties near p99.</summary>

The 0.5% is on rank. The reported value could correspond to a true rank anywhere from 0.985 to 0.995 (for the 99th percentile, 0.99 ± 0.005). Values in that band may differ by far more than 0.5% of 300 ms, especially in a heavy tail. Look at the distribution around those ranks before relying on the number. With heavy ties, such as many requests at exactly 300 ms, a value's rank is an interval, which is a second reason not to read the error as a percentage of the value.

</details>

**Takeaway:** quantile sketches bound rank error, not value error, and percentiles must be merged as summaries, not averaged. With ties, rank is an interval. t-digest accuracy has to be tested on your data. A reservoir is a uniform sample with statistical rank bounds but a thin tail, and merging reservoirs needs the population counts.

## References

[^ds1]: Apache DataSketches documentation, ["Quantiles Sketches Overview"](https://datasketches.apache.org/docs/QuantilesAll/QuantilesOverview.html), read 23 Oct 2026. Error is defined on rank, not value, with the 1% median example; the rank-error band and its dependence on the value distribution; sketches are mergeable; the user-selectable `QuantileSearchCriteria`, inclusive (the default, "a common definition in some of the theoretical literature") or exclusive (compatible with the older Quantiles sketch). The interval reading of rank under ties, and the 100-ms example, are the lesson's own explanation of why a convention is needed. The lognormal figures and the p99 averaging comparison are the lesson's own numpy simulation (illustrative data).
[^ds2]: Apache DataSketches documentation, ["KLL Sketch"](https://datasketches.apache.org/docs/KLL/KLLSketch.html). Normalized rank error of about 1.65% at `K = 200` compared with 1.73% for the classic quantiles sketch at `K = 128`; read the page for the confidence level and conditions.
[^kll1]: Zohar Karnin, Kevin Lang, and Edo Liberty, ["Optimal Quantile Approximation in Streams"](https://arxiv.org/abs/1603.05346), arXiv:1603.05346 (FOCS 2016). Abstract only was read: an ε-approximate sketch estimates rank with additive error `ε·n` and probability at least `1 − δ`.
[^td1]: Ted Dunning and Otmar Ertl, ["Computing Extremely Accurate Quantiles Using t-Digests"](https://arxiv.org/abs/1902.04023), arXiv:1902.04023 (PDF [v1](https://arxiv.org/pdf/1902.04023), 22 pages), read 23 Oct 2026. Section 2.3 and 2.4, p. 6: the scale function forces clusters near the beginning or end of the digest to be small, possibly a single sample, and a linear scale function gives nearly uniform clusters and constant absolute error. Section 2.5, p. 8: a merged digest is not necessarily the same as one computed from all the data, the union of strongly ordered digests is in general only weakly ordered, which "makes it difficult to compute rigorous error bounds," and in practice merged digests still gave accurate estimates. The abstract also claims accuracy that is relative rather than absolute, robustness to skewed or ordered data, and combinable summaries; those are the authors' claims, and the lesson does not derive any tail guarantee from them.
[^td2]: Ted Dunning, [t-digest repository README](https://github.com/tdunning/t-digest). Description as a variant of one-dimensional k-means with mergeable summaries and scale functions; the accuracy figures there are the README's own claims and not a strict guarantee of the kind given for KLL.
[^ds3]: Apache DataSketches documentation, ["t-Digest"](https://datasketches.apache.org/docs/tdigest/tdigest.html). Empirical, with no mathematical basis for estimating its error; results depend on input data; numeric data only; interpolated values.
[^v1]: Jeffrey S. Vitter, ["Random Sampling with a Reservoir,"](https://www.cs.umd.edu/~samir/498/vitter.pdf) ACM Transactions on Mathematical Software 11(1), March 1985, pp. 37-57 (21-page PDF copy), read 23 Oct 2026. Section 2, "Reservoir Algorithms and Algorithm R": Definition 1 of a reservoir algorithm and the description of Algorithm R, printed p. 39 (PDF p. 3), where record `t + 1` becomes a candidate with probability `n/(t + 1)` and replaces a randomly chosen current candidate (the paper's `n` is this lesson's `k`); Section 3, Theorem 1 and the `n/(t + 1)` inclusion probability, printed pp. 40-41 (PDF pp. 4-5).
[^hoef]: Wassily Hoeffding, ["Probability Inequalities for Sums of Bounded Random Variables,"](https://www.csee.umbc.edu/~lomonaco/f08/643/hwk643/Hoeffding.pdf) Journal of the American Statistical Association 58(301), March 1963, pp. 13-30, read 23 Oct 2026 from a scanned copy. Section 6, "Sampling from a Finite Population," printed p. 28 (PDF p. 16): the bounds of Theorems 1 to 3 for a sample with replacement also bound the mean of a sample without replacement (Theorem 4). Applying them to the 0/1 indicator "value at or below x" gives the single-value bound; the two-sided factor 2 doubles the one-sided bound and is the lesson's reading.
[^dkw]: Wikipedia, ["Dvoretzky-Kiefer-Wolfowitz inequality,"](https://en.wikipedia.org/wiki/Dvoretzky%E2%80%93Kiefer%E2%80%93Wolfowitz_inequality) read 23 Oct 2026. For `n` independent, identically distributed draws, the worst gap between the empirical and true distribution functions exceeds ε with probability at most `Ce^(−2nε²)`; Massart (1990) proved the constant `C = 2`. Massart's paper was not read directly. The uniform bound is stated for independent draws, so for a reservoir (sampling without replacement) the lesson relies on Hoeffding for a single value and on its own simulation for the whole curve.
[^ds4]: Apache DataSketches documentation, ["Reservoir Sampling Sketches"](https://datasketches.apache.org/docs/Sampling/ReservoirSamplingSketches.html), read 23 Oct 2026. Uniform sample of size `k` from an unweighted stream of unknown length. Processing the whole stream with a single instance makes all elements equally likely and all permutations of the input equally likely; for a union the guarantee is only that each element is equally likely to be selected, and the permutation guarantee no longer applies. The union weights each reservoir by its size and the total items presented to it.
