# PDPTW Column Generation Solver

Java implementation of bidirectional labeling column generation for the Pickup and Delivery Problem with Time Windows (Gschwind et al. 2018).

## Requirements

- Java 21+
- IBM CPLEX (optional but recommended): default path `D:\Application_install\Cplex`
  - Override with environment variable `CPLEX_STUDIO_DIR`

## Build and Run

```bat
build.bat
verify.bat PDPTW_instances\RC\AA30_12.ll
run.bat PDPTW_instances\RC\AA30_12.ll
run.bat PDPTW_instances\RC\AA30_12.ll --bp --time=120
verify-all.bat
```

When CPLEX is available, the solver prints `[RMP] using CPLEX` on the first RMP solve; otherwise it falls back to the built-in simplex solver.

## Options (Main)

| Flag | Description |
|------|-------------|
| `--bp` | Enable Branch-and-Price |
| `--nocuts` | Disable Subset-Row cuts |
| `--nong` | Disable NG-route relaxation |
| `--ngk=N` | NG-set size (default 6) |
| `--nodes=N` | Max B&B nodes (default 100) |
| `--time=N` | Time limit in seconds (default 300) |

## JVM tuning (large instances)

```bat
java -Dpdp.pricing.maxRoutesPerIter=500 -Dpdp.pricing.timeLimitMs=60000 ...
```

Default caps (via `SolverConfig`): 500 routes per pricing iteration, 200k labels, 500 CG iterations.

## Verify results

| Result | Meaning |
|--------|---------|
| **PASS** | LP bound valid, no artificial columns, audit clean |
| **LIMITED** | Algorithm correct but CG did not fully converge within budget |
| **FAIL** | Correctness defect (audit mismatch or invalid bound) |

## Git workflow

Each phase is committed separately on `master`:

1. `chore: initial PDPTW solver baseline`
2. `feat: integrate CPLEX for RMP with LPSolver fallback`
3. `fix: enforce vehicle limit and full route feasibility checks`
4. `perf: cap pricing routes and unify solver defaults`
5. `feat: maxRouteDuration, SR cuts each iter, precedence branching, Diag args`
6. `docs: add bat build scripts and verification guide`

## Benchmark reference (Li & Lim)

| Instance | Known best (approx.) |
|----------|---------------------|
| lc101 | ~828.94 |
| lc102 | ~828.94 |

Large LL instances may report **LIMITED** until pricing/CG budgets are increased.
