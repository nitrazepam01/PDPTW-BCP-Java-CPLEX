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
```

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

## Verify results

- **PASS**: LP bound valid, no artificial columns, audit clean
- **LIMITED**: Algorithm correct but CG did not fully converge (performance budget)
- **FAIL**: Correctness defect (audit mismatch or invalid bound)
