---
title: "CI, artifacts, and environment promotion"
subtitle: "Build once, identify the result by content, and promote that same artifact through environments while configuration stays outside it."
description: "Separate continuous integration, continuous delivery, and continuous deployment, see why an image digest identifies what was tested and a tag does not, and keep environment configuration separate from the artifact being promoted."
readingTime: "5 min"
---

A pipeline is a chain of evidence. Each stage is only meaningful if the thing it approves is the thing that eventually runs in production. That sounds obvious, and it is routinely broken by rebuilding the code per environment or by deploying a name that quietly points at something new.

## Three terms that are often merged

| Term | What it means | Who or what decides to ship |
| --- | --- | --- |
| Continuous integration | Merge often and verify each change by building and testing it | Not about shipping |
| Continuous delivery | Software stays deployable throughout its life and can be deployed on demand | A person or policy chooses when |
| Continuous deployment | Every change that passes the pipeline goes to production automatically | The pipeline |

Martin Fowler describes continuous delivery as building software so it can be released at any time, achieved by continuous integration, building executables, running automated tests on them, and pushing them into increasingly production-like environments through a deployment pipeline. He also stresses that continuous deployment, where every change goes to production automatically, is different, and that you cannot do continuous deployment without doing continuous delivery.[^fowler-cd] Fowler lists "push-button deployments of any version of the software to any environment on demand" as an indicator, but that does not erase the compatibility floor: an old version may not run against data already migrated, or against today's configuration and dependencies, as the [rollback lesson](/deployments/#releases-and-experiments) covers. A team may do continuous delivery without continuous deployment for good reasons, such as regulation or a business-chosen release date. Deploying (putting a version on servers) and releasing (exposing behavior to users) are also separate, which [feature flags and progressive delivery](/deployments/#releases-and-experiments) take up.

## A pipeline orders evidence by cost

A deployment pipeline breaks the build into stages where each stage gives more confidence, usually at more cost in time. Early stages find most problems fast, and later ones probe more thoroughly. The first stage usually compiles and produces the binaries that later stages use.[^fowler-dp] A fast unit stage, then integration and contract checks, then deployed smoke tests and the slower suites, fit the testing ideas from [testing boundaries and a practical test portfolio](/deployments/#testing-and-delivery).

## Promote the same artifact

If staging tests one build and production runs a fresh rebuild of the same commit, the staging result says nothing certain about production. Compilers, base images, and downloaded dependencies can differ between builds unless the build is hermetic. The SRE book describes hermetic builds as insensitive to the libraries installed on the build machine, and describes packages that are named, versioned with a unique hash, and signed.[^sre-release]

For containers, the identifier that does this job is the **digest**. Kubernetes documentation says digests are hashes of an image's content and are immutable, while tags can be moved to point at different images. It recommends avoiding `:latest` in production, using a meaningful tag and/or a digest, and warns that with tags a registry change can leave you with a mix of old and new code running.[^k8s-images]

Two limits keep "exact tested bytes" honest. A digest identifies content, not whether the content came from a trusted build, so provenance still needs separate verification, for example signed attestations checked against expected builder identities.[^slsa] And a multi-architecture reference is an image index: its digest selects among per-platform manifests, so different nodes can run different platform artifacts.[^oci] Record and test every platform you ship, or pin per-platform digests.

<figure class="lesson-figure" tabindex="0" aria-label="One artifact promoted through environments">
  <a href="/images/notebooks/deployments/promote-one-artifact.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/notebooks/deployments/promote-one-artifact.svg" width="960" height="540" loading="lazy" alt="A single build produces one artifact identified by a content digest. The same artifact is promoted left to right through test, staging, and production. Under each environment is a separate box of environment configuration holding database addresses, credentials, and hostnames, which differ per environment. A note says that promotion moves a reference to the same digest, never a rebuild, that a digest identifies content but not trusted provenance, that a multi-platform digest selects per-platform artifacts that each need testing, and that configuration is injected at deploy time instead of being baked into the artifact." />
  </a>
  <figcaption>Figure 1. Promotion moves a reference to one built artifact. Environment configuration sits beside it and is injected at deploy time.</figcaption>
</figure>

A practical consequence is that the deployment record should store the digest, not a tag, and the pipeline's "promote" step should copy or point at that digest, never re-run the build. Rollback then means pointing at a previous known digest. That restores code only, as [deployments, flags, and rollbacks](/system/learn/deployments-flags-and-rollbacks/) explains.

## Keep configuration out of the artifact

The twelve-factor method defines config as everything likely to vary between deploys: backing-service handles, credentials, and per-deploy hostnames. It requires strict separation of config from code, and proposes environment variables, with a test that the codebase could be open-sourced at any moment without exposing credentials.[^12factor] Whatever the mechanism, the principle is that one artifact plus different config equals different environments.

Config is still a change and still needs verification. The SRE book describes packaging configuration as a versioned snapshot alongside binaries, and also notes that a system test can pass while a configuration test fails, so a result can be valid hermetically but not operationally.[^sre-release][^sre-hermetic] A change to configuration alone can cause an incident, so it should flow through review, staged rollout, and an audit trail like code.

A failure trace: staging builds image `app:1.8` and passes. A base-image update alone does not change `app:1.8`, which is already built and pushed. But a scheduled job later rebuilds the same commit and re-pushes the `app:1.8` tag, picking up the new base layers, and a scale-out on a node without a cached copy pulls it. New pods run different bytes from old pods and from what staging tested, with no commit to explain it.[^docker] Pinning the digest makes that substitution visible.

<details class="knowledge-check">
<summary>Staging passes, then the pipeline rebuilds from the same commit for production because "it is the same code." Name two ways the production result can differ, and the fix.</summary>

The rebuild can pull different dependency or base-image versions, and embed different build-time settings, so production runs bytes nobody tested. The fix is to build once, record the digest, test that exact artifact, and promote the digest to production. Anything that must differ per environment goes in separate configuration injected at deploy time.

</details>

**Takeaway:** continuous integration verifies, continuous delivery keeps software releasable, and continuous deployment ships automatically. Build once, identify the artifact by digest, promote that same artifact through environments, and keep environment-specific configuration separate and reviewed.

## References

[^fowler-cd]: Martin Fowler, ["Continuous Delivery"](https://martinfowler.com/bliki/ContinuousDelivery.html), bliki entry, read 2026-10-24 UTC. Definition, the indicator list quoted above (including "push-button deployments of any version of the software to any environment on demand"), the role of a deployment pipeline, and the distinction from continuous deployment ("In order to do Continuous Deployment you must be doing Continuous Delivery"). The compatibility-floor qualification is the author's own.
[^fowler-dp]: Martin Fowler, ["Deployment Pipeline"](https://martinfowler.com/bliki/DeploymentPipeline.html), bliki entry, read 2026-10-23 UTC. Stages give increasing confidence at more time cost; the first stage usually compiles and provides binaries; production deployment is usually the final stage.
[^sre-release]: Adkins et al. (eds.), *Site Reliability Engineering* (O'Reilly, 2016), ch. 8, ["Release Engineering"](https://sre.google/sre-book/release-engineering/), sections "Hermetic Builds," "Packaging" (packages versioned with a unique hash and signed; labels such as dev, canary, and production applied to package versions), and "Configuration Management" (configuration with the binary, separately, or as a snapshot package), read 2026-10-23 UTC. The page's headings have no anchors, so sections are cited by name.
[^k8s-images]: Kubernetes documentation, [Images: Image names](https://kubernetes.io/docs/concepts/containers/images/#image-names) and [Updating images](https://kubernetes.io/docs/concepts/containers/images/#updating-images), read 2026-10-24 UTC (live site; no version number is shown on the page). Image tags versus digests; avoid `:latest` in production; digest pinning avoids a mix of old and new code.
[^oci]: Open Container Initiative, [Image Index Specification](https://github.com/opencontainers/image-spec/blob/main/image-index.md) (an index's `manifests` array lists per-platform manifests, each with an optional `platform` object), read 2026-10-24 UTC on the `main` branch; and Kubernetes, [Multi-architecture images with image indexes](https://kubernetes.io/docs/concepts/containers/images/#multi-architecture-images-with-image-indexes). That nodes may then run different platform artifacts, and the advice to test each platform, are the author's inference.
[^slsa]: SLSA specification v1.2, [Verifying artifacts: How to verify](https://slsa.dev/spec/v1.2/verifying-artifacts#how-to-verify), read 2026-10-24 UTC (v1.2 is the current version; v1.0 pages are marked retired). Verification should check the builder identity against trusted builders, verify the provenance signature, and check `buildType` and `externalParameters` against expectations. That a digest alone does not carry this information is the author's reading.
[^docker]: Docker documentation, [Building best practices: Rebuild your images often](https://docs.docker.com/build/building/best-practices/#rebuild-your-images-often) and "Pin base image versions" on the same page, read 2026-10-24 UTC: an image is a snapshot of its base layers at build time, and a base tag that is moved is picked up only when the image is rebuilt. The scheduled-rebuild-and-re-push chain in the failure trace is a hypothetical example.
[^12factor]: Adam Wiggins, *The Twelve-Factor App*, ["III. Config"](https://12factor.net/config), read 2026-10-24 UTC. Definition of config, strict separation from code, environment variables, and the open-source litmus test. The twelve-factor method is one opinionated approach, not a universal standard.
[^sre-hermetic]: SRE book ch. 17, "Testing for Reliability," [Production Tests](https://sre.google/sre-book/testing-reliability/#production-tests) and [Configuration test](https://sre.google/sre-book/testing-reliability/#configuration-test), read 2026-10-24 UTC: a system test that passes while the configuration test fails is "valid hermetically, but not operationally."
