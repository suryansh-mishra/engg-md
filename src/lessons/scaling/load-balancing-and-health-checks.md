---
title: "Load balancing and health checks"
subtitle: "Spread requests across a pool, and stop sending them to servers that cannot serve."
description: "How a load balancer picks a server, how active and passive health checks detect trouble, why checks are imperfect, and what fail-open behavior protects against."
readingTime: "6 min"
---

A load balancer sits in front of a pool of interchangeable servers, picks one for each request, and stops picking servers it believes are broken. Both halves rely on imperfect information: the choice uses stale or partial load data, and the belief comes from health checks that can be wrong in either direction.

## Choosing a server

Algorithms range from simple round-robin to ones that consider servers' load and health.[^vitillo-lb] AWS's Application Load Balancer, for example, defaults to round robin and can instead use least outstanding requests.[^alb-intro]

Load-aware choices have a trap. If a balancer caches each server's reported load, a server that just joined with load zero gets hammered until the next sample, then is marked busy and ignored: a herding effect. Picking two servers at random and sending the request to the less loaded one combines delayed load information with the protection randomness gives.[^vitillo-lb]

## Detecting broken servers

A balancer can learn about failures in two ways. A **passive** check watches real traffic: a request that times out, is unreachable, or returns a status your policy treats as a health failure (for example 5xx, depending on configuration) counts against the server. An **active** check needs the server to expose a health endpoint that the balancer queries periodically.[^vitillo-lb] Active checks typically have an interval, a timeout, and thresholds for how many consecutive results change a target's state.[^alb-hc]

Detection takes time. Assume a 10-second interval and removal after three consecutive failures, and suppose three servers share 300 requests per second round-robin. Checks run at t = 0, 10, 20, 30 seconds, and results and the routing update are assumed instant. Server 3 starts failing every request just after the healthy t = 0 check, so the first failed check is at 10 seconds and the third, which removes it, is at 30. In that window it received 100 requests per second for 30 seconds: about 3,000 failed requests. A fault that begins right before a check is caught sooner, with the third failure at 20 seconds. Shorter intervals or lower thresholds shrink the window but raise the chance of removing a healthy server after a brief blip. These numbers are assumptions for the example, not defaults.

<figure class="lesson-figure" tabindex="0">
  <a href="/images/lessons/scaling/health-check-detection-window.svg" target="_blank" rel="noopener noreferrer" aria-label="Open diagram at full size">
    <img src="/images/lessons/scaling/health-check-detection-window.svg" width="960" height="540" loading="lazy" alt="A load balancer routes to three servers; server 3 has failed. A timeline marks a healthy check at 0 seconds, the failure starting just after it, failed checks at 10, 20, and 30 seconds, and removal at 30 seconds, with about 3,000 failed requests in the window, assuming instant check results and routing updates. A note contrasts a naive balancer removing every server with a fail-open balancer ignoring the checks." />
  </a>
  <figcaption>Removal is not instant: the check interval and threshold set how long a bad server keeps receiving traffic.</figcaption>
</figure>

## What a check can and cannot say

A check is a question put to one server. Shallow checks confirm that a process is listening or returns 200. Local checks look at resources the server does not share with peers, such as its disk. Dependency checks exercise things like a database.[^vitillo-health][^builders] Deeper checks catch more, but a dependency check can fail on every server at once for a reason no server can fix.

That is the central risk. If the database is slow and every server fails a check that queries it, a naive balancer removes the whole pool and turns a degraded service into a full outage.[^vitillo-health] A smarter balancer notices that a large fraction is unhealthy, treats the checks as unreliable, and keeps routing. ALB documents this fail-open behavior: if every target in a group is unhealthy, it routes to all of them.[^alb-hc]

Fail-open is a mitigation, not a proof. Partial failures can make servers flap in and out without crossing its threshold, and Amazon's engineers say they cannot prove fail-open triggers as expected for every overload or gray failure. They tend to restrict fast-acting balancer checks to local checks and leave dependency checks to slower, more careful systems.[^builders] A server failing quickly can also attract more traffic under a least-requests policy, since fast errors look like fast service.[^builders]

<details class="knowledge-check">
<summary>Your health endpoint runs a database query. The database slows down, and all eight servers begin failing the check. What are two reasonable responses, and what does each trade away?</summary>

Make the balancer fail open or ignore checks when most of the pool fails, which keeps serving but may route to genuinely broken servers. Or make the balancer check only local health and have a separate system react to dependency health, which avoids fleet-wide removal but detects dependency-induced problems more slowly.

</details>

## Take it with you

A load balancer's picture of the pool is delayed and incomplete. Choose check depth by asking whether a failure is local to one server or shared by all, set interval and thresholds knowing the detection window they create, and make sure the balancer cannot remove every server on one shared failure.

## References

[^alb-intro]: AWS, "What is an Application Load Balancer?" (Elastic Load Balancing User Guide). Supports routing to healthy targets and the default round robin or least outstanding requests algorithms. https://docs.aws.amazon.com/elasticloadbalancing/latest/application/introduction.html
[^alb-hc]: AWS, "Health checks for Application Load Balancer target groups." Supports health check interval, timeout, and thresholds, and routing to all targets when all are unhealthy. https://docs.aws.amazon.com/elasticloadbalancing/latest/application/target-group-health-checks.html
[^vitillo-lb]: Vitillo, R., *Understanding Distributed Systems* (edition and publisher not verified in the supplied copy), Ch. 14 "Load balancing" and "Health checks," printed pp. 136–138 (PDF pp. 138–140). Supports load-balancing algorithms, the herding effect of cached load metrics, power of two random choices, and passive versus active health checks.
[^vitillo-health]: Vitillo, *Understanding Distributed Systems*, Ch. 17 "Health endpoint," printed pp. 187–188 (PDF pp. 189–190). Supports the health endpoint, liveness, local, and dependency checks, and the risk of all instances failing a check with a naive balancer removing all of them.
[^builders]: Amazon Web Services, "Implementing health checks," Amazon Builders' Library (Dec. 2019), sections "Health check tradeoffs," "Ways to measure health," and "Fail open." Supports correlated check failures, fast-failing servers attracting traffic under least-requests balancing, fail-open limits, and favoring local checks for fast balancer action. https://aws.amazon.com/builders-library/implementing-health-checks/
