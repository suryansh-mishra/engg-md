---
title: "Networking in containers and services"
subtitle: "A container usually gets its network view from a namespace, often shared by its Pod, joined to the rest by virtual links and address-rewriting rules. An ordinary Service is a stable virtual address that picks a backend per new connection, and readiness steers future selection, not who may finish old connections."
description: "How containers get their own network view with namespaces and veth pairs, how Kubernetes Services, EndpointSlices and kube-proxy rules choose backends, in-cluster DNS search paths, and why readiness is not connection draining, with a loopback drain demo."
readingTime: "10 min"
---

Container networking looks like magic until you see that it is built from a few ordinary kernel features: a separate set of network resources per namespace, a virtual cable between two of them, and rules that rewrite packet destinations. Kubernetes adds names and a control loop on top. This lesson follows one connection from a pod to a Service and then focuses on the operational trap: taking a pod out of rotation does not end the connections it already has, and the change takes time to reach every proxy. For the service-level patterns, see [Load balancing and health checks](/system/learn/load-balancing-and-health-checks/) and the [Production networking section](/networking/#production-networking).

## Namespaces and virtual links

A **network namespace** isolates network devices, the IPv4 and IPv6 stacks, routing tables, firewall rules, the port-number space, and per-namespace entries under `/proc/net`.[^man-netns] So two listeners on port 8080 conflict if they share a namespace and do not if they are in different ones. A container need not have its own namespace: all containers in one Kubernetes Pod share the Pod's network namespace, IP address and port space (and reach each other on `localhost`), and a Pod with `hostNetwork` uses the node's.[^k8s-pods] A **veth** pair is a virtual Ethernet cable with two ends; a packet sent on one end is received on the other, and the ends can be placed in different namespaces to connect them.[^man-veth] A typical container setup puts one end inside the container as `eth0` and leaves the other in the host namespace, where routing or a bridge carries traffic onward. Network plugins differ in how they do that. The Kubernetes model gives each Pod a cluster-wide unique IP and, barring intentional segmentation such as network policy, lets Pods reach each other directly without NAT; clusters allocate non-overlapping ranges for Pods, Services and Nodes.[^k8s-netmodel][^k8s-cluster-net]

Creating namespaces and links needs privileges and I did not run any such commands here. The listing commands below are read-only, work on your own host, and are **Linux and cluster only; not executed on this Mac**:

```text
ip -br addr                 # interfaces and addresses in the current namespace
ip route get 10.96.0.10     # which route and interface the kernel would use
ss -tn state established    # your own established TCP sockets
kubectl get endpointslices -l kubernetes.io/service-name=<service> -o wide
```

## A Service is a virtual IP

An ordinary (ClusterIP) Kubernetes Service gets a stable virtual IP; headless Services have no cluster IP, and ExternalName Services map to a DNS name instead.[^k8s-service] In the iptables proxy mode, kube-proxy installs rules on each node that match that IP and port and redirect to per-endpoint rules using destination NAT; by default a backend is chosen at random (or by session affinity) when a connection is first matched.[^k8s-vips] In iptables mode the virtual IP is typically not assigned to any interface, since rules match it; other modes bind it differently (a 2018 description of the IPVS proxier has it bind Service IPs to a dummy interface).[^k8s-ipvs] The choice is **per connection, not per request**. After the first packet, the kernel's connection-tracking entry keeps later packets of that connection on the same backend. Other proxy modes use different mechanisms; the connection-level choice is the same idea. Conntrack entries for established TCP connections have a long idle timeout by default (432000 s in the kernel documentation for `nf_conntrack_tcp_timeout_established`), so a long-lived connection stays pinned.[^k8s-conntrack]

<figure class="lesson-figure" tabindex="0" aria-label="Scrollable diagram of a pod reaching a Service through a veth pair and destination rewriting">
  <a href="/images/notebooks/networking/pod-to-service-path.svg" target="_blank" rel="noopener noreferrer" aria-label="Open the pod to Service path diagram at full size">
    <img src="/images/notebooks/networking/pod-to-service-path.svg" width="900" height="440" loading="lazy" alt="Pod A in its own (Pod-shared) network namespace connects through a veth pair to the node's root namespace. Rules there rewrite the destination of traffic to the Service virtual IP. Pod B is ready and gets new connections. Pod C is terminating: once the change propagates it stops being selected for new connections, and its existing connections last until it closes them. A note says readiness does not close established connections." />
  </a>
  <figcaption>Figure 1. One connection from a pod to a Service. Original diagram; addresses are examples from private ranges.</figcaption>
</figure>

## Which backends count

The Service's backends are listed in **EndpointSlices**, each with conditions: `serving`, `ready` and `terminating`. When a pod gets a deletion timestamp it is marked terminating, and service proxies normally ignore terminating endpoints. How terminating endpoints are used when none are ready depends on the traffic policy (for example, some external-traffic cases fall back to serving-and-terminating endpoints).[^k8s-slices] [^k8s-vips] A readiness probe failure similarly removes the pod from the ready set. Both are *asynchronous*: the API server, EndpointSlice controller and every node's proxy must observe the change, so selection moves to other pods only after propagation, not instantly. For an L4 Service rule the change applies to new **connections**; an L7 proxy decides separately about new requests on old connections. Kubernetes' own pod documentation states the shutdown contract: the kubelet sends SIGTERM to the container's main process and SIGKILL when the termination grace period (30 seconds by default) ends. That budget already includes any `preStop` hook, so a hook that sleeps 10 s leaves about 20 s after SIGTERM, not a fresh 30 s.[^k8s-podlife] What happens in between is the application's job: stop accepting, finish in-flight requests, tell long-lived peers to reconnect (HTTP/2 GOAWAY, for example), close, and exit before the deadline. Endpoint updates propagate asynchronously, so a pod that exits immediately on SIGTERM can still receive a few late connections; a short pause before closing the listener is a common mitigation, which depends on your proxy and load balancer.

## Names inside the cluster

Pods using the usual `ClusterFirst` DNS policy (the default when none is set; configurable per Pod, and `hostNetwork` Pods need `ClusterFirstWithHostNet` to match) get a resolver configuration with a search list built from their namespace and the cluster domain, plus `ndots:5` by default. A query for `data` is tried as `data.<namespace>.svc.cluster.local` first, which is why a bare name only finds Services in the same namespace, and `data.prod` reaches another.[^k8s-dns] Names with fewer than five dots go through the search list first, so each external lookup can trigger several failed queries before the real one. That interacts with the DNS caching and negative-answer behavior from the DNS lesson.

## What I ran

`drain_demo.py` models a connection-level balancer over two loopback backends (127.0.0.1, OS-chosen ports) with no propagation delay; it is a model of the *behavior*, not of kube-proxy. Its accept loops use short timeouts and a stop flag, and the program checks that every thread joined. Actual output on macOS, Python 3.14:

```text
1. long-lived connection c1 landed on A; reply: A:1
2. A marked not ready; 3 new connections landed on: ['B', 'B', 'B']
   c1 on A still works: A:2
3. direct connect to A after it stopped accepting: ConnectionRefusedError
   c1 still works while A drains: A:3
4. A's drain deadline passed and it closed what remained; c1 now: closed by server
5. every server thread joined: True
```

Step 2 is "not ready": new connections move, the old one keeps working. Step 3 is the listener closing: new connects are refused but the established socket keeps serving. Step 4 is what a hard stop looks like to a client that never reconnects (EOF or a reset, depending on timing). Only macOS was exercised, six repeats with the same result; the stop flag, not a cross-thread close, is what ends the accept loop, so the demo does not depend on platform wake-up behavior.

[Download drain_demo.py](/examples/networking/drain_demo.py)

## Failure trace

| Symptom | Likely cause | Check |
| --- | --- | --- |
| Errors for a few seconds during every deploy | Pod exits on SIGTERM while endpoints still point at it | Endpoint removal timing; pause, then drain; grace period |
| Clients keep hitting a pod marked not ready | Propagation delay, or established connections are not closed | Endpoint update age; connection age; GOAWAY or `Connection: close` |
| One pod gets all the load | Long-lived connections were pinned at connect time | Per-connection balancing; connection limits; per-request balancing |
| Slow external lookups from pods | Search list and `ndots:5` expand names | `/etc/resolv.conf` in the pod; trailing dot on names |
| Connection fails between pods on different nodes | Overlapping ranges, missing route or network policy | Pod CIDRs; `ip route get`; policies; plugin docs |

<details class="knowledge-check">
  <summary>A pod fails its readiness probe. Do its existing client connections close?</summary>
  <p>No. Readiness removes the pod from the set that receives new connections once the change propagates. Established connections keep flowing to it until one side closes them, and whether new requests on them continue depends on the proxy. To drain, the application must stop accepting, finish in-flight work, signal long-lived clients to reconnect, and exit before the grace period ends.</p>
</details>

**Takeaway:** A container (or Pod) gets its network view from a namespace joined by veth and rules; an ordinary Service picks a backend once per connection; readiness and termination steer *new* selection, after propagation, and do not close old connections. Draining is application work done inside the grace period.

## References

[^man-netns]: Linux man-pages 6.19, [network_namespaces(7)](https://man7.org/linux/man-pages/man7/network_namespaces.7.html), read 2026-10-23.
[^man-veth]: Linux man-pages 6.19, [veth(4)](https://man7.org/linux/man-pages/man4/veth.4.html), read 2026-10-23.
[^k8s-pods]: Kubernetes documentation, [Pods, "Pod networking"](https://kubernetes.io/docs/concepts/workloads/pods/#pod-networking), read 2026-10-23.
[^k8s-netmodel]: Kubernetes documentation, [Services, Load Balancing, and Networking](https://kubernetes.io/docs/concepts/services-networking/), "The Kubernetes network model", read 2026-10-23.
[^k8s-service]: Kubernetes documentation, [Service](https://kubernetes.io/docs/concepts/services-networking/service/), "Headless Services" and "type: ExternalName", read 2026-10-23.
[^k8s-cluster-net]: Kubernetes documentation, [Cluster Networking](https://kubernetes.io/docs/concepts/cluster-administration/networking/), read 2026-10-23.
[^k8s-vips]: Kubernetes documentation, [Virtual IPs and Service Proxies](https://kubernetes.io/docs/reference/networking/virtual-ips/), "Proxy modes", "iptables proxy mode" and "Traffic to terminating endpoints", read 2026-10-23 (page describes Kubernetes 1.37).
[^k8s-ipvs]: Kubernetes blog, [IPVS-Based In-Cluster Load Balancing Deep Dive](https://kubernetes.io/blog/2018/07/09/ipvs-based-in-cluster-load-balancing-deep-dive/#ipvs-service-network-topology), "IPVS Service network topology" (2018; the proxier ensures a `kube-ipvs0` dummy interface, binds Service IPs and creates virtual servers; a historical implementation example, not a recommendation or current default).
[^k8s-conntrack]: Linux kernel documentation 7.3.0, [Netfilter Conntrack Sysfs variables](https://docs.kernel.org/networking/nf_conntrack-sysctl.html), `nf_conntrack_tcp_timeout_established`, read 2026-10-23.
[^k8s-slices]: Kubernetes documentation, [EndpointSlices, "Conditions"](https://kubernetes.io/docs/concepts/services-networking/endpoint-slices/), read 2026-10-23.
[^k8s-podlife]: Kubernetes documentation, [Pod Lifecycle, "Termination of Pods"](https://kubernetes.io/docs/concepts/workloads/pods/pod-lifecycle/), read 2026-10-23.
[^k8s-dns]: Kubernetes documentation, [DNS for Services and Pods](https://kubernetes.io/docs/concepts/services-networking/dns-pod-service/), "Namespaces of Services", read 2026-10-23.
