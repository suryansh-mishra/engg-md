"""A/A peeking and a sample-ratio-mismatch check. Standard library only.

Both arms have the same true conversion rate, so every "significant" result is a
false positive. The SRM part only reports p-values: it sets no alert threshold,
because the threshold is a choice a team should make in advance.
Run: python3 ab_peeking_srm.py
"""
import math
import random

P = 0.10  # true conversion rate in BOTH arms
PER_LOOK = 500  # users added to each arm between looks
LOOKS = 20
EXPERIMENTS = 400
Z_CRIT = 1.96  # two-sided 5%


def z_stat(conv_a: int, conv_b: int, n: int) -> float:
    pooled = (conv_a + conv_b) / (2 * n)
    se = math.sqrt(pooled * (1 - pooled) * 2 / n)
    return 0.0 if se == 0 else (conv_b - conv_a) / (n * se)


def run_experiment(rng: random.Random) -> tuple[bool, bool]:
    conv_a = conv_b = 0
    ever_significant = False
    for look in range(1, LOOKS + 1):
        conv_a += sum(rng.random() < P for _ in range(PER_LOOK))
        conv_b += sum(rng.random() < P for _ in range(PER_LOOK))
        if abs(z_stat(conv_a, conv_b, look * PER_LOOK)) > Z_CRIT:
            ever_significant = True
    final_significant = abs(z_stat(conv_a, conv_b, LOOKS * PER_LOOK)) > Z_CRIT
    return ever_significant, final_significant


def srm_p_value(n_a: int, n_b: int, expected_a: float = 0.5) -> float:
    total = n_a + n_b
    exp_a, exp_b = total * expected_a, total * (1 - expected_a)
    chi2 = (n_a - exp_a) ** 2 / exp_a + (n_b - exp_b) ** 2 / exp_b
    return math.erfc(math.sqrt(chi2 / 2))  # chi-square survival, 1 degree of freedom


def main() -> None:
    rng = random.Random(7)
    results = [run_experiment(rng) for _ in range(EXPERIMENTS)]
    peeked = sum(r[0] for r in results) / EXPERIMENTS
    fixed = sum(r[1] for r in results) / EXPERIMENTS
    print(f"{EXPERIMENTS} A/A experiments, {LOOKS} looks each")
    print(f"  stop at first p<0.05 look: {peeked:.1%} false positives")
    print(f"  one look at the planned end: {fixed:.1%} false positives")

    print("sample ratio check for a planned 50/50 split (p-values only, no threshold set)")
    for n_a, n_b in ((50_000, 50_100), (50_000, 51_500)):
        print(f"  {n_a} vs {n_b}: p = {srm_p_value(n_a, n_b):.4g}")


if __name__ == "__main__":
    main()
