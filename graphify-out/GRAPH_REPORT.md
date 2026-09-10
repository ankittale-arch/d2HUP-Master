# Graph Report - d2HUP  (2026-09-10)

## Corpus Check
- 22 files · ~492,334 words
- Verdict: corpus is large enough that graph structure adds value.

## Summary
- 199 nodes · 501 edges · 10 communities (7 shown, 3 thin omitted)
- Extraction: 91% EXTRACTED · 9% INFERRED · 0% AMBIGUOUS · INFERRED: 43 edges (avg confidence: 0.8)
- Token cost: 0 input · 0 output

## Community Hubs (Navigation)
- Caul Tree Mining
- D2HUP Miner Core
- D2HUP Config & Testing
- Benchmark Runner
- Parallel & Dataset I/O
- Two-Phase TWU Miner
- Parallel Benchmark Runner
- Brute-Force HUI Miner
- Parallel Correctness Tests
- Package Root

## God Nodes (most connected - your core abstractions)
1. `Transaction` - 62 edges
2. `D2HupMiner` - 26 edges
3. `Omega` - 24 edges
4. `CaulD2HupMiner` - 18 edges
5. `Caul` - 14 edges
6. `BenchmarkRunner` - 14 edges
7. `TwoPhaseTwuMiner` - 13 edges
8. `D2HupParallel` - 9 edges
9. `RootChildTask` - 9 edges
10. `ParallelBenchmarkRunner` - 9 edges

## Surprising Connections (you probably didn't know these)
- `Caul` --references--> `CaulUtilityList`  [EXTRACTED]
  src/main/java/com/dissertation/d2hup/algorithm/Caul.java → src/main/java/com/dissertation/d2hup/algorithm/CaulUtilityList.java
- `D2HupMiner` --references--> `Omega`  [EXTRACTED]
  src/main/java/com/dissertation/d2hup/algorithm/D2HupMiner.java → src/main/java/com/dissertation/d2hup/algorithm/Omega.java
- `Table1Fixture` --references--> `Omega`  [EXTRACTED]
  src/test/java/com/dissertation/d2hup/algorithm/Table1Fixture.java → src/main/java/com/dissertation/d2hup/algorithm/Omega.java
- `RootChildTask` --references--> `Caul`  [EXTRACTED]
  src/main/java/com/dissertation/d2hup/algorithm/D2HupParallel.java → src/main/java/com/dissertation/d2hup/algorithm/Caul.java
- `RootChildTask` --references--> `SummaryEntry`  [EXTRACTED]
  src/main/java/com/dissertation/d2hup/algorithm/D2HupParallel.java → src/main/java/com/dissertation/d2hup/algorithm/Caul.java

## Import Cycles
- None detected.

## Communities (10 total, 3 thin omitted)

### Community 0 - "Caul Tree Mining"
Cohesion: 0.10
Nodes (14): ForkJoinPool, java.util.concurrent.RecursiveAction, Caul, SummaryEntry, CaulD2HupMiner, SubtreeResult, D2HupParallel, Override (+6 more)

### Community 1 - "D2HUP Miner Core"
Cohesion: 0.11
Nodes (8): CaulUtilityList, ChildBoundFn, D2HupMiner, FunctionalInterface, RootItemStats, Override, Transaction, Table1Fixture

### Community 2 - "D2HUP Config & Testing"
Cohesion: 0.13
Nodes (7): org.junit.jupiter.api.Test, Config, Result, CaulD2HupMinerTest, D2HupMinerTest, TwoPhaseTwuMinerTest, SPMFParserTest

### Community 3 - "Benchmark Runner"
Cohesion: 0.21
Nodes (7): AlgoResult, AlgoRun, BenchmarkRunner, FunctionalInterface, MemorySampler, RunOutcome, TimedRun

### Community 4 - "Parallel & Dataset I/O"
Cohesion: 0.18
Nodes (4): java.util.concurrent.ForkJoinPool, DatasetStats, Stats, SPMFParser

### Community 5 - "Two-Phase TWU Miner"
Cohesion: 0.24
Nodes (4): AbortedException, Result, TwoPhaseTwuMiner, TxnView

### Community 6 - "Parallel Benchmark Runner"
Cohesion: 0.38
Nodes (3): MemorySampler, ParallelBenchmarkRunner, RunStats

## Knowledge Gaps
- **1 isolated node(s):** `com.dissertation:d2hup`
  These have ≤1 connection - possible missing edges or undocumented components. (Counts symbols only; 26 node(s) total have ≤1 connection when file, concept and rationale nodes are included.)
- **3 thin communities (<3 nodes) omitted from report** — run `graphify query` to explore isolated nodes.

## Suggested Questions
_Questions this graph is uniquely positioned to answer:_

- **Why does `Transaction` connect `D2HUP Miner Core` to `Caul Tree Mining`, `D2HUP Config & Testing`, `Benchmark Runner`, `Parallel & Dataset I/O`, `Two-Phase TWU Miner`, `Parallel Benchmark Runner`, `Brute-Force HUI Miner`, `Parallel Correctness Tests`?**
  _High betweenness centrality (0.571) - this node is a cross-community bridge._
- **Why does `BenchmarkRunner` connect `Benchmark Runner` to `Parallel & Dataset I/O`?**
  _High betweenness centrality (0.106) - this node is a cross-community bridge._
- **Why does `Omega` connect `Caul Tree Mining` to `Parallel Correctness Tests`, `D2HUP Miner Core`, `D2HUP Config & Testing`?**
  _High betweenness centrality (0.105) - this node is a cross-community bridge._
- **What connects `com.dissertation:d2hup` to the rest of the system?**
  _1 weakly-connected nodes found - possible documentation gaps or missing edges._
- **Should `Caul Tree Mining` be split into smaller, more focused modules?**
  _Cohesion score 0.10434782608695652 - nodes in this community are weakly interconnected._
- **Should `D2HUP Miner Core` be split into smaller, more focused modules?**
  _Cohesion score 0.11219512195121951 - nodes in this community are weakly interconnected._
- **Should `D2HUP Config & Testing` be split into smaller, more focused modules?**
  _Cohesion score 0.12535612535612536 - nodes in this community are weakly interconnected._