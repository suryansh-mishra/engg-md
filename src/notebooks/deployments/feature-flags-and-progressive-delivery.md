---
title: "Feature flags and progressive delivery"
subtitle: "A flag separates releasing behavior from deploying code. It is a runtime control with an owner, a rollout rule, and a removal date."
description: "Use feature flags to ship code dark, ramp exposure by stable buckets, and keep a kill switch, while handling stale flag state, audit, cleanup, and data that the flagged code has already written."
readingTime: "6 min"
---

Deploying puts code on servers. **Releasing** exposes behavior to users. A **feature flag** (or toggle) makes those two events independent: the code ships switched off, and a runtime decision turns it on later for some or all users. The SRE workbook describes feature-flag and experiment frameworks the same way, as letting you separate feature launches from binary releases, so a binary containing several features can have them enabled one at a time.[^sre-flags]

That is a different axis from deployment topology (see [recreate, rolling, and blue-green deployments](/deployments/#releases-and-experiments)) and from a product experiment (see [A/B testing and experiment validity](/deployments/#releases-and-experiments)). Flags give you the control, and the other two say how you roll out and what you learn.

## Flags are not all the same

Pete Hodgson's taxonomy separates flags by purpose and lifetime:

| Kind | Purpose | Typical life |
| --- | --- | --- |
| Release | Ship incomplete or unlaunched code safely | Short: about a week or two, longer if product-driven |
| Experiment | Send each user down one variant to compare | Hours to weeks, then removed |
| Ops | Let operators disable or degrade a feature | Short, except a few long-lived kill switches |

His point is to manage the categories differently, because a short-lived release flag and a long-lived kill switch have different needs.[^hodgson] OpenFeature's introduction lists these same uses, canary releases, A/B testing, and kill-switch degradation, and says that full use of flags needs a system with an admin interface, audit trails, and environment management, because the configuration must be dynamic enough to change without a redeploy.[^of-intro]

## Ramp by stable buckets

A gradual rollout needs a rule that decides who is in the first 5%. The rule must be **stable**: the same user keeps the same answer on repeat visits, or the experience flickers and your measurements blur. The Hodgson article describes this as a cohort that consistently experiences a feature as on or off, for instance chosen by a modulo of the user ID.[^hodgson]

A common design hashes a stable identifier together with the flag key, and compares the result to the current percentage. The flagd fractional operation works in this way: its bucketing value is optional and, if omitted, defaults to the flag key combined with the targeting key, with salting by flag key intended to keep assignments independent across flags.[^flagd] This gives three properties you can check:

- **Stable:** the same inputs always give the same answer.
- **Monotonic ramp:** raising 5% to 25% only adds users, so nobody who had the feature loses it.
- **Approximately independent across flags:** two 50% flags overlap by about 25%, not 50%. Salting by flag key gives approximate decorrelation under the usual assumptions about a good hash, not mathematical independence for every possible input.

[Download bucketing_ramp.py](/examples/deployments/bucketing_ramp.py) implements this with SHA-256 and the Python standard library. It encodes the key as a JSON array of `[flag_key, unit_id]`, so `("flag:a", "b")` and `("flag", "a:b")` cannot collide the way `f"{flag_key}:{unit_id}"` can, and it rejects percentages outside 0 to 100. When run, it printed enabled shares of 1.00%, 4.93%, 25.06%, and 50.12% for 1%, 5%, 25%, and 50% targets over 100,000 synthetic users, the assertion that each ramp step only adds users held, and two flags at 50% overlapped by 24.98%. Bucketing on a per-request ID instead of a user ID changed one user's arm 492 times in 1,000 requests, which is why the unit must be chosen deliberately. OpenFeature standardizes the evaluation API, not the bucketing algorithm. Its targeting key "uniquely identifies the subject," and providers may require it for fractional evaluation and "may behave unpredictably" if it is missing.[^of-context]

<figure class="lesson-figure" tabindex="0" aria-label="Flag evaluation with context, stable bucket, and fallback">
  <a href="/images/notebooks/deployments/flag-evaluation-flow.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/flag-evaluation-flow.svg" width="960" height="540" loading="lazy" alt="A flow from left to right. The application asks a flag client for a flag with a default value and a context holding a stable targeting key. The client asks a provider, which holds the rules, applies a stable bucket from the flag key and targeting key, and returns a value with variant and reason. If evaluation fails or the provider reports an error, the client returns the supplied default; whether stale cached rules are served or replaced by the default is an explicit policy. Below, a lifecycle strip: create with an owner and expiry, ramp, full release, then delete the flag and the old code path. A note says a flag turned off hides behavior but does not remove data the new path already wrote." />
  </a>
  <figcaption>Figure 1. Evaluation takes a context and a default and always answers. Lifecycle matters as much as the runtime path.</figcaption>
</figure>

## Failure, staleness, and the kill switch

An evaluation must never take down the application. OpenFeature specifies that clients return a supplied default value on abnormal execution and that evaluation details carry a variant, a reason, and an error code, so choose each default for the case when the flag service is unreachable.[^of-eval] Providers can also report a `STALE` state through a `PROVIDER_STALE` event, meaning cached rules cannot be considered up to date, and a provider may still return cached values with a reason such as `STALE` or `CACHED`.[^of-events] The specification does not make stale state force the default, so decide the policy yourself: serve stale rules for a bounded time, or fall back to a safe default, per flag. Flag changes propagate with delay, so for some period old and new decisions coexist across instances, caches, and clients. A kill switch that depends on a slow poll is a slow kill switch. Measure how long a change takes to take effect, and keep the safe default off for risky behavior.

## Hygiene decides whether flags help

- **Owner and purpose.** Hodgson suggests human-readable descriptions and metadata such as creation date, a contact, and an expiration date for short-lived flags.[^hodgson]
- **Audit.** Record who changed which flag, when, and to what, since flag changes can cause incidents like any configuration change.
- **Not authorization.** A flag decides which experience to show, not who is allowed to do what. Hodgson's "permissioning" toggles gate product features by user group, and the server must still enforce access control on every protected action, whatever the flag says.[^hodgson]
- **Cleanup.** Hodgson calls flags inventory with a carrying cost, with removal tasks, expiration dates, or caps on how many exist.[^hodgson] Delete the flag and the dead code path together.
- **Data compatibility.** A flag that is off hides behavior but not data. If the new path wrote records in a new shape, the old path must still read them. See [safe schema migrations and backfills](/system/learn/safe-schema-migrations-and-backfills/) and [rollback, drains, and compatible changes](/deployments/#releases-and-experiments).

<details class="knowledge-check">
<summary>A team ramps a flag from 5% to 20%, but users who had the feature at 5% report that it vanished. What probably went wrong, and why does it matter?</summary>

The assignment is not monotonic or not stable: it may re-randomize on each change, or use an unstable key such as a session or request ID. Users flip between experiences, which confuses them and corrupts any comparison. Hash a stable identifier with the flag key and compare it to a threshold so each ramp step only adds users.

</details>

**Takeaway:** flags decouple release from deploy, but they are configuration with failure modes. Bucket on a stable unit, choose safe defaults, measure propagation, assign an owner and an expiry, and remember that turning a flag off does not remove what the flagged code already wrote.

## References

[^sre-flags]: Warner and Davidovič, "Canarying Releases," *The Site Reliability Workbook* (O'Reilly, 2018; CC BY-NC-ND 4.0), ch. 16, section [Release Engineering and Canarying](https://sre.google/workbook/canarying-releases/#release-engineering-and-canarying), read 2026-10-24 UTC: feature flag or experiment frameworks "allow you to separate feature launches from binary releases."
[^hodgson]: Pete Hodgson, ["Feature Toggles (aka Feature Flags),"](https://martinfowler.com/articles/feature-toggles.html) martinfowler.com, 9 October 2017 revision note, read 2026-10-24 UTC. Sections [Release Toggles](https://martinfowler.com/articles/feature-toggles.html#ReleaseToggles), [Experiment Toggles](https://martinfowler.com/articles/feature-toggles.html#ExperimentToggles), [Ops Toggles](https://martinfowler.com/articles/feature-toggles.html#OpsToggles), [Permissioning Toggles](https://martinfowler.com/articles/feature-toggles.html#PermissioningToggles) (premium and alpha/beta features by user group), [Toggle Configuration](https://martinfowler.com/articles/feature-toggles.html#ToggleConfiguration), and [Managing the carrying cost](https://martinfowler.com/articles/feature-toggles.html#ManagingTheCarryingCostOfFeatureToggles). That a flag is not an access-control mechanism is the author's point, not Hodgson's.
[^of-intro]: OpenFeature documentation, [Introduction](https://openfeature.dev/docs/reference/intro/), read 2026-10-24 UTC; the site shows no spec version. Lists canary releases, A/B testing, and kill-switch use cases and the need for admin UI, audit trails, and environment management.
[^flagd]: flagd documentation, [Fractional operation](https://flagd.dev/reference/custom-operations/fractional-operation/), read 2026-10-24 UTC; no version shown. Bucketing value defaults to the flag key and targeting key; salting with the flag key keeps assignments independent across flags. This describes flagd only. Other providers may bucket differently, and the "approximate" qualification is the author's.
[^of-context]: OpenFeature Specification, [Evaluation Context, requirement 3.1.1](https://openfeature.dev/specification/sections/evaluation-context#requirement-311), read 2026-10-24 UTC: the optional targeting key "uniquely identifies the subject"; providers may require it for fractional evaluation and "may behave unpredictably" if absent.
[^of-eval]: OpenFeature Specification, [Flag Evaluation, requirement 1.4.10](https://openfeature.dev/specification/sections/flag-evaluation#requirement-1410) (abnormal execution returns the default) and [requirement 1.7.1](https://openfeature.dev/specification/sections/flag-evaluation#requirement-171) (client provider status: `NOT_READY`, `READY`, `STALE`, `ERROR`, `FATAL`), read 2026-10-24 UTC. Evaluation takes a required default value; evaluation details include variant, reason, and error code.
[^of-events]: OpenFeature Specification, [Events, requirement 5.1.1](https://openfeature.dev/specification/sections/events#requirement-511) (a provider that caches rule sets or evaluated flags and cannot consider them up to date "can signal this by emitting a `PROVIDER_STALE` event," which maps to status `STALE`) and [Providers, requirement 2.2.5](https://openfeature.dev/specification/sections/providers#requirement-225) (the reason may be `STALE`, `CACHED`, and others), read 2026-10-24 UTC. That the specification does not force the default for stale state is the author's reading of those requirements; check your SDK and provider.
