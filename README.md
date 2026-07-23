# PDPTW 论文复现交接与继续实现指南

> 对应论文：Timo Gschwind, Stefan Irnich, Ann-Kathrin Rothenbaecher,
> Christian Tilk, "Bidirectional labeling in column-generation algorithms for
> pickup-and-delivery problems", EJOR 266 (2018), 521-530。

> 本文档是当前项目的继续复现主文档。后续 Agent 应先完整阅读本文档，再修改代码。
> 本文档只以当前项目源码、项目内独立 MILP 校验器和上述论文为依据；不使用
> `reference/` 或项目外的 `Pattern` 内容。

## 0. 文档结论和使用规则

> **状态口径（2026-07-24）**：本文早期章节保留了各阶段的历史问题和修复过程；
> 如果早期章节与第 18 节或本段的“当前状态”冲突，以第 18 节及本段为准。后续 Agent
> 不应把历史中的“未实现”句子当成当前源码状态，也不应把“已实现工程化版本”误读成
> “已经获得论文级 exact 证书”。每次代码提交都必须同步更新第 18.3 的矩阵和第 18.9
> 的证据清单。

当前程序已经形成一条可以运行的 PDPTW 列生成链路：

```text
集合覆盖 RMP
+ CPLEX / 自研两阶段单纯形
+ 前后向标签生成
+ 标签合并和约化成本审计
+ Subset-Row cuts
+ 默认贪心整数化
+ 实验性 Branch-and-Price
+ 独立弧流 MILP 校验器
```

但是，当前程序还不能被描述为论文算法的完整、精确复现。最关键的原因是：

1. elementary strong/weak dominance、tiny exhaustive oracle、forward-only、backward-only
   与 static half-way 的 `SS`/`SW` 策略已完成交叉验证；dynamic `SS`/`SW` 也已在同一
   solver 中实现并通过 420 次 tiny pricing 回归。
2. static half-way 和 dynamic half-way 已接入；dynamic 使用 Tilk et al. (2017) 的
   queue/bound 更新规则。最终 merge 的中点过滤已完成单调边界审计和专项路线 oracle；
   当前 immediate dominance 的触发时机与论文批量 dominance 统计不同，因此动态标签数
   只能作为当前实现的工程基线，不能直接当作论文实验复现。
3. 无 NG、所有活动行均已进入定价且三类人工质量为零时，完整 elementary pricing 可给出
   容差修正下界；`AA30_12` 的 no-cuts 和 60 条 SR cuts 两种 B&P 根节点都已闭合。
   NG 与 validity 未认证的 row family 仍不能升级为论文级 LP/BCP 证书。
4. Master 已改为严格词典序 Phase-I/Phase-II：先以零真实路线成本最小化 base、robust、
   branch 三类人工质量，归零后锁定人工变量并优化真实成本；只有穷尽 Phase-I 定价才能
   生成不可行证明，limited pricing 不允许剪枝。LP backend 仍缺少完整的 unbounded/numerical
   状态细分。
5. SR、rounded-capacity 和 2-path robust cuts 已在现有 `CutManager`/`MasterProblem` 中
   形成可重复的工程化闭环；robust row 现在把“原问题有效不等式认证”和“逐弧定价对偶
   能力”分为两个独立 gate。已认证 SR/RCI/2-path/additive test rows 的 exhaustive pricing、
   完整 master 和代表性 child-tree 证据均已通过；兼容构造器创建的未知 row 默认 validity
   为 `NOT_CERTIFIED`，不能自动升级为 exact。
6. 车辆数和 `SET_OUTFLOW` 分支已经形成主问题行、对偶、定价弧成本、Phase-I 松弛和
   DTI/PTI repair 闭环；Verify 已同时关闭 no-cuts 与 active SR/robust rows 的
   root-fractional child tree，并新增无 cuts 的 `SET_OUTFLOW -> vehicle-count` 两层树和默认
   cap=60 下的 K3+C5 真实 SR separation/child inheritance 证书。后者通过 chordless C5
   保证加 cut 后根仍为 4.5 车辆分数解，不依赖人为压制第二条 cut；`e32bc07` 又复用现有
   6-request SET_OUTFLOW fixture，预装两条 SR rows 后关闭 5-node、depth=2 的树，所有节点
   都继承 `activeSrRows=2`，depth-2 节点同时有两条 branch rows。仍缺默认 separation 在
   更大非整数树中动态产生多 cut 的广覆盖，以及论文全量实验表。
7. `Verify --tiny-oracle` 已用 5 个内存实例、60 组 dual 和 7 种策略独立校验
   elementary pricing；incomplete 文件运行仍标为 `LIMITED` 并非 PASS。
8. 当前所谓 NG-route 既不是该论文已实现的内容，也不是标准 ng-path 状态转移。
9. `dfa6330` 已加入 `--paper-exact` / `--profile=paper-exact`：默认启用 elementary
   Branch-Cut-and-Price、SR + robust cuts、`BIDIRECTIONAL_DYNAMIC`（Bi-Dy-SS）、TAILORED
   SR dominance、NG off 和 depth-first；`27f987e`/`e32bc07` 又加入 dual-dependent
   arc-reduced heuristic pass、无新列后 unrestricted exact fallback、树级 workload 聚合和
   `PAPER_HEURISTIC_STATS`。`631b8b7` 又在同一 pricer 中加入独立的
   `pdp.pricing.heuristic.ignoreOpen` 开关和 `HEURISTIC_IGNORE_OPEN` dominance；该 profile
   现在声明
   `ARC_REDUCED_THEN_EXACT,paperArcReduced=true,paperIgnoreOpen=true,paperHeuristic=true`。
   ignore-open 只用于 non-exhaustive heuristic pass，unrestricted exact pass 始终恢复原
   `STRONG/WEAK` 规则，因此该加速器不能单独生成 lower bound、不可行证明或最优性证明。

后续工作必须遵守以下规则：

- 沿用当前目录和类的职责，不建立平行的第二套 solver 框架。
- 优先在现有类中增加嵌套结果类型、小型私有帮助类和方法。
- 不为了“代码看起来整洁”随意拆出新文件。
- 确实需要新文件时，先说明现有文件为什么无法承载，再取得老师或用户同意。
- correctness 先于性能；任何截断都必须显式传播状态，不能伪装成 optimal。
- 任何“下界”“精确”“最优”声明都必须有对应证书和独立测试。
- 不以 `Verify PASS`、目标值偶然相等或某个算例成功替代完整正确性证明。

## 1. 环境、构建和当前基线

### 1.1 环境

- Java 21 或更高版本。
- IBM ILOG CPLEX。默认安装根目录为 `D:\Application_install\Cplex`。
- 可用环境变量 `CPLEX_STUDIO_DIR` 覆盖默认 CPLEX 根目录。
- 所有命令均可从 PowerShell 执行。

### 1.2 构建与运行

```powershell
Set-Location G:\optbp\PDPTW20260528\PDPTW20260528
& .\build.bat
& .\run.bat PDPTW_instances\RC\AA30_12.ll
& .\verify.bat PDPTW_instances\RC\AA30_12.ll
& .\run.bat PDPTW_instances\RC\AA30_12.ll --bp --nodes=100 --time=120
& .\run.bat PDPTW_instances\RC\AA30_12.ll --paper-exact --time=120
```

独立弧流 MILP：

```powershell
& .\milp\run.ps1 `
  -Instance '..\PDPTW_instances\RC\AA30_12.ll' `
  -TimeLimit 60 `
  -Threads 1
```

### 1.3 `AA30_12.ll` 当前实时基线

2026-07-23 在同一工作区实测：

| 路径 | 目标值 | 状态 | 车辆 | 时间 |
|---|---:|---|---:|---:|
| 默认 STATIC + cuts/NG / `Verify` | 421.69942981 | `PRICING_COMPLETE`，版本 `823/823`；证书门控关闭，退出 2 | 2 | 约 1-2 s |
| STATIC-SW + cuts/NG / `Verify` | 421.69942981 | `PRICING_COMPLETE`，版本 `823/823`；证书门控关闭，`STRONG/WEAK` | 2 | 约 1 s |
| 显式 FULL + cuts/NG / `Verify` | 421.69942981 | `PRICING_LIMITED`，版本 `1093/1093`，退出 2 | 2 | 约 1-2 s |
| STATIC-SS + `--nocuts --nong` | 421.69942981 | `LP_OPTIMAL`，版本 `580/580` | 2 | 约 1 s |
| STATIC-SW + `--nocuts --nong` | 421.69942981 | `LP_OPTIMAL`，版本 `580/580` | 2 | 约 1 s |
| DYNAMIC-SS + `--nocuts --nong` | 421.69942981 | `LP_OPTIMAL`，版本 `610/610` | 2 | 约 1 s |
| DYNAMIC-SW + `--nocuts --nong` | 421.69942981 | `LP_OPTIMAL`，版本 `584/584` | 2 | 约 1 s |
| FORWARD + `--nocuts --nong` | 421.69942981 | `LP_OPTIMAL`，版本 `580/580` | 2 | 约 1 s |
| BACKWARD + `--nocuts --nong` | 421.69942981 | `LP_OPTIMAL`，版本 `557/557` | 2 | 约 1 s |
| FULL + `--nocuts --nong` | 421.69942981 | `LP_OPTIMAL`，版本 `700/700` | 2 | 约 1-2 s |
| 弧流 MILP | 421.69942981 | `Optimal`，gap 0 | 2 | 7.122 s |

MILP 提供了这个算例的独立最优性证明。列生成取得同一可行解并不自动证明其
pricing 或 LP relaxation 已被精确求解。

策略切换：

```powershell
& .\run.bat PDPTW_instances\RC\AA30_12.ll --pricing=static --nocuts --nong
& .\run.bat PDPTW_instances\RC\AA30_12.ll --pricing=static-sw --nocuts --nong
& .\run.bat PDPTW_instances\RC\AA30_12.ll --pricing=full --nocuts --nong
& .\run.bat PDPTW_instances\RC\AA30_12.ll --pricing=forward --nocuts --nong
& .\run.bat PDPTW_instances\RC\AA30_12.ll --pricing=backward --nocuts --nong
& .\run.bat PDPTW_instances\RC\AA30_12.ll --pricing=dynamic --nocuts --nong
& .\run.bat PDPTW_instances\RC\AA30_12.ll --pricing=dynamic-sw --nocuts --nong
```

### 1.4 已修复并保留的 `Verify` 误判回归

强制只执行一次 CG，并把 pricing 输出限制为 100 条路线：

```powershell
$cplexHome = if ($env:CPLEX_STUDIO_DIR) {
  $env:CPLEX_STUDIO_DIR
} else {
  'D:\Application_install\Cplex'
}
$env:PATH = "$cplexHome\cplex\bin\x64_win64;$env:PATH"
$cp = "target\classes;$cplexHome\cplex\lib\cplex.jar"
& java '-Dpdp.cg.maxIterations=1' `
  '-Dpdp.pricing.maxRoutesPerIter=100' `
  -cp $cp pdp.Verify PDPTW_instances\RC\AA30_12.ll
```

修复前，pricing 明确返回并截取 100 条负约化成本路线，新增列尚未触发 RMP
重求解，但 `Verify` 仍输出 `RESULT: PASS`。

Phase 1 后，同一命令返回：

```text
CG Status: ITERATION_LIMIT
final RMP synchronised
modelVersion == solvedVersion
Proven LP Lower Bound: unavailable
RESULT: LIMITED (inconclusive; no optimality/lower-bound proof)
process exit code: 2
```

`Verify` 退出码合同为：全 PASS 时 `0`，任一 FAIL 时 `1`，只有 LIMITED 时 `2`；若
所有输入都不存在、实际执行算例数为 0，也返回 `1`。

## 2. 当前目录和所有权边界

后续实现按下表归属到现有目录，不另建平行模块。

| 目录或文件 | 当前职责 | 后续允许承载的内容 |
|---|---|---|
| `src/main/java/pdp/Main.java` | CLI、实例遍历、结果落盘 | 新 CLI 参数、状态输出，不放算法主体 |
| `src/main/java/pdp/SolverConfig.java` | JVM 默认参数 | pricing 模式、half-way、cut/branch 限额的集中默认值 |
| `src/main/java/pdp/data/` | 节点、请求、实例解析 | 输入验证、编号映射、预处理后的安全弧集合 |
| `src/main/java/pdp/colgen/` | 列、RMP、CG、LP 后端 | CG 状态机、精确收敛证书、RMP 行和对偶 |
| `src/main/java/pdp/labeling/` | 标签、REF、双向 pricing | 正确支配、half-way、定价状态、统计和安全预处理 |
| `src/main/java/pdp/cuts/` | SR cut 与分离 | SR 精确实现、robust cut 行及其 pricing 贡献 |
| `src/main/java/pdp/branching/` | 实验性 B&P | 论文车辆数/集合出流分支、节点状态和最优性闭环 |
| `src/main/java/pdp/solver/` | 总控、路线和解 | 最终结果状态、可行性和证书汇总 |
| `src/main/java/pdp/Verify.java` | 回归验证 | tiny oracle、pricing/RMP/CG/branch 一体化测试入口 |
| `src/main/java/pdp/Diag.java` | 单实例诊断 | 标签计数、终止原因、对偶与约化成本跟踪 |
| `src/main/java/pdp/colgen/LPSolverTest.java` | 自研 LP 测试 | CPLEX/自研 LP 对照和对偶符号测试 |
| `milp/src/ArcMilpSolver.java` | 独立弧流 MILP | 小实例最优值 oracle，不接入列生成运行时 |
| `milp/model.md` | MILP 数学说明 | 只维护 MILP，不重复本文档 |
| `PDPTW_instances/` | 算例 | 原始算例和必要的转换算例，不放程序源码 |

禁止的结构变化：

- 不新增第二个 `engine/`、`core/` 或 `algorithm/` 来复制现有逻辑。
- 不把当前 27 个核心 Java 文件整体迁移或改包名。
- 不新建一个与 `ColumnGenerationSolver` 并行的“新版 CG”。
- 不新建一个与 `BidirectionalLabelingSolver` 并行的“论文版 pricing”。
- 不让 MILP 成为列生成内部组件；它必须保持独立 oracle 身份。

## 3. 数学口径

### 3.1 图和请求

论文内部编号为：

```text
V = {0, 1, ..., n, n+1, ..., 2n, 2n+1}
P = {1, ..., n}
D = {n+1, ..., 2n}
R = {(i, i+n) | i in P}
```

- `0` 是起点仓库。
- `2n+1` 是终点仓库。
- pickup `i` 与 delivery `i+n` 构成一个请求。
- pickup 需求为正，delivery 需求为其相反数。
- 每辆车容量为 `Q`，最多使用 `K` 辆车。

当前 `PDPTWInstance` 对输入重新排列为：

```text
index 0: start depot
index 1: request 0 pickup
index 2: request 0 delivery
index 3: request 1 pickup
index 4: request 1 delivery
...
last index: end depot
```

因此当前主程序输出的是内部 index，不一定是输入文件的原始节点 ID。MILP 报告同时
输出内部编号和原始 ID。后续若改善输出，应在 `PDPTWInstance` 内维护映射，不要改变
算法内部 index 约定。

### 3.2 路线集合模型

对每条可行 elementary PDPTW 路线 `r` 使用变量 `lambda_r`：

```text
min  sum_r c_r lambda_r

s.t. sum_r a_ir lambda_r >= 1    for each request i
     sum_r lambda_r <= K
     lambda_r >= 0                LP relaxation
```

论文原式为 set partitioning 等式。由于成本和时间满足三角性质，论文使用等价的
set covering 形式。当前 `MasterProblem` 使用 `>= 1`，这一点与论文说明一致。

### 3.3 人工列

人工列只用于保证初始 RMP 可行：

- 每个人工列覆盖一个请求。
- 目标系数为大惩罚 `1e7`。
- 不消耗车辆。
- 精确完成时所有人工列必须为零。

### 3.4 对偶及约化成本

记请求覆盖行对偶为 `pi_i >= 0`，车辆上限行对偶为 `mu <= 0`。路线约化成本：

```text
rc(r) = c_r - mu - sum_i a_ir pi_i
```

当前代码采用论文的 alpha 分摊：

```text
split(pickup_i, alpha)   = alpha * pi_i
split(delivery_i, alpha) = (1-alpha) * pi_i
split(depot, alpha)      = mu

arcRC(i,j,alpha)
  = c_ij - 0.5 * split(i,alpha) - 0.5 * split(j,alpha)
```

- 前向使用 `alpha = 1`，请求对偶放在 pickup。
- 后向使用 `alpha = 0`，请求对偶放在 delivery。
- 一条完整路线经过起终点后，车辆对偶恰好被扣除一次。

### 3.5 DTI 和 PTI

论文的关键理论点不是“用了两个方向”本身，而是两个方向使用不同的约化成本矩阵：

- 前向矩阵必须满足 delivery triangle inequality，简称 DTI。
- 后向矩阵必须满足 pickup triangle inequality，简称 PTI。
- `alpha=1` 配合原始三角成本产生前向 DTI。
- `alpha=0` 配合原始三角成本产生后向 PTI。

只有在对应三角不等式成立时，论文的强支配 Rule 2、Rule 4 才能使用。
后续加入 robust cut 或 branch row 的弧对偶后，矩阵可能破坏 DTI/PTI，必须执行论文
描述的成本矩阵修复，不能继续假定欧氏距离自动保证它们成立。

## 4. 当前端到端执行链

```mermaid
flowchart TD
  Main["Main / Verify"] --> Load["PDPTWInstance.loadFromFile"]
  Load --> Solver["PDPTWSolver.solve"]
  Solver -->|"default"| CG["ColumnGenerationSolver.solve"]
  Solver -->|"--bp"| BP["BranchAndPrice.solve"]
  BP --> CG
  CG --> RMP["MasterProblem.solve"]
  RMP --> LP["CPLEX or LPSolver"]
  LP --> Duals["request / fleet / cut duals"]
  Duals --> Pricing["BidirectionalLabelingSolver.solvePricing"]
  Pricing --> REF["ResourceExtensionFunction"]
  REF --> Merge["compatible + mergeCorrection"]
  Merge --> NewCols["negative reduced-cost columns"]
  NewCols --> RMP
  RMP --> Separate["CutManager.separateCuts"]
  Separate --> RMP
  CG --> Heuristic["greedy integer extraction"]
  BP --> BranchRows["vehicle / arc / precedence rows"]
  BranchRows --> RMP
  BranchRows --> Pricing
  Heuristic --> Check["Solution + RouteChecker"]
  Oracle["ArcMilpSolver"] -. "independent objective check" .-> Check
```

### 4.1 默认路径

`Main` 解析参数并加载实例，`PDPTWSolver` 创建 `ColumnGenerationSolver`：

1. 建立空路线、单请求路线和人工列。
2. 求解当前 RMP。
3. 提取请求、车辆和 SR cut 对偶。
4. 执行 pricing。
5. 将负约化成本路线加入 RMP。
6. 从当前 LP 解分离 SR cuts。
7. 没有新列或达到迭代限制时退出。
8. 用 LP 列池进行贪心整数化。
9. `Solution.isFeasible` 重新检查最终路线。

第 7 步已使用 `PricingResult` 区分完整定价、时间/标签/merge/返回路线限制和错误。
只有 elementary pricing 完整、RMP current、无 cuts/NG/branch rows 且正人工变量质量不超过
`1e-7` 时，结果才可升级为 `LP_OPTIMAL`。

### 4.2 `--bp` 路径

`BranchAndPrice` 在每个节点重新创建 `ColumnGenerationSolver`，添加父节点列和当前分支
行，然后求解节点 LP。以下问题曾经存在，现已在后续阶段修复或降级为明确的未完成项：

- 人工列重复和 stale RMP 状态：已由列插入/模型版本门控处理；仍需在更复杂的节点继承
  组合上继续回归。
- 分支行对偶：车辆数和 `SET_OUTFLOW` dual 已进入 pricing arc contribution，并经过
  DTI/PTI repair 与 direct reduced-cost audit。
- `ARC_FORCE`、`ARC_FORBID`、`PRECEDENCE`：仅保留旧输入兼容，不由论文 exact branch
  选择器使用。
- “找到 incumbent 就 optimal”：已改为 `TreeStatus`、open-node、剪枝计数和全局下界
  门控；只有完整树关闭且节点 bound 合法才报告 `OPTIMAL`。

当前仍未完成的是：对新 row family 逐类提供 validity 证明、默认 cut 配置下更大实例的
非整数树级回归，以及论文全量 strategy/workload 表。论文式节点/树/cut-family/termination
统计管线已经闭合；SR tailored dominance 已在 elementary 模式闭合，NG/non-elementary
自动回退到保守 equality。
root-fractional 小树的具体证据以第 17.8 和 17.10 为准。

## 5. 初始审计快照（历史，非当前 HEAD）

### 5.1 输入和数据层

文件：

- `data/Node.java`
- `data/Request.java`
- `data/PDPTWInstance.java`

已实现：

- Li & Lim 风格 9 列输入解析。
- pickup 与 delivery 配对。
- 欧氏距离矩阵。
- 基于最早离开时间的基础弧可行性矩阵。
- 容量、车辆数和最大路线时长存储。

当时缺口：

- `feasibleArc` 基本没有进入 pricing 扩展流程，预处理没有带来实际剪枝。
- 输入字段数量、需求符号、配对唯一性、时间窗和容量缺少系统验证。
- 原始节点 ID 与内部 index 没有正式映射 API，输出容易被误读。
- `maxRouteDuration` 直接取仓库时间窗长度，缺少格式语义说明。
- 解析器遇到错误 pickup 引用时有 fallback 推断，可能掩盖损坏输入。

### 5.2 列对象

文件：`colgen/Column.java`。

一列保存：

- 节点序列。
- 原始路线成本。
- 生成时的约化成本快照。
- 服务请求集合。
- 人工列标志。
- 车辆行系数。
- SR cut 系数缓存接口。

注意：`reducedCost` 只是列生成时的快照。RMP 对偶更新后，该字段不再代表当前
约化成本，不应拿它作为后续迭代的真值。

### 5.3 Restricted Master Problem

文件：`colgen/MasterProblem.java`。

当前行顺序：

```text
[request covering rows]
[fleet row]
[active SR rows]
[branch rows]
```

当前优点：

- 行顺序明确，便于提取请求、车辆和 cut 对偶。
- 人工列不消耗车辆。
- 新增 cuts/branch rules 后会重建已有列的系数。
- CPLEX 返回 primal 和 dual。

当时缺口：

- 每次 RMP 求解都重新创建 CPLEX 模型，没有持久模型、basis warm start 或增量加列。
- branch dual 没有单独暴露给 pricing。
- 行类型只通过内部位置隐式区分，缺少稳定 row descriptor。
- 自研 LP 对 unbounded/singular 等状态的表达不完整。
- `dispose` 当前无实际资源管理含义。

### 5.4 LP 后端

文件：

- `colgen/LpSolverBackend.java`
- `colgen/CplexLPSolver.java`
- `colgen/LPSolver.java`

优先尝试 CPLEX；类或 native library 不可用时退回自研两阶段 tableau simplex。
自研 solver 使用 Bland 规则，并通过最优基矩阵求解 `B^T y = c_B` 恢复对偶。

它适合做 fallback 和小规模对照，不应在完成论文性能复现前作为主要性能基准。

### 5.5 标签状态

文件：`labeling/Label.java`。

当前标签状态：

```text
direction
currentNode
reducedCost
time
load
completed requests
open requests
ng critical set
SR relevant-visit counters
full partial path
```

论文强支配要求：

```text
Forward L1 dominates L2 if:
  same node
  rc1 <= rc2
  time1 <= time2
  completed1 subset completed2
  open1 subset open2

Backward L1 dominates L2 if:
  same node
  rc1 <= rc2
  time1 >= time2
  completed1 subset completed2
  open1 subset open2
```

当前 elementary strong dominance 已按论文 Rule 2、Rule 4 使用 `completed/open` subset。
forward 保持更早时间优，backward 保持更晚 latest time 优；load 取更小优。SR 状态默认
使用 Jepsen Proposition 6 的 tailored residue/slack 比较；NG critical state 仍要求相等，且
NG/non-elementary pricing 会把 SR dominance 自动回退为 conservative equality。被支配标签
会失活，队列取出时跳过 inactive 标签。

### 5.6 Resource Extension Functions

文件：`labeling/ResourceExtensionFunction.java`。

前向扩展检查：

- 不能回到起点仓库。
- pickup 未 open、未 completed。
- delivery 对应请求必须 open。
- 到达时间与时间窗。
- 当前载重在 `[0,Q]`。
- 可选最大路线时长。
- 请求对偶、车辆对偶和 SR dual contribution。

后向扩展反向维护 open/completed、latest time 和 load。当前状态约定与论文公式的
表示方式不完全相同，但 `AA30_12` 上的合并路线通过直接约化成本 audit。

`Verify --tiny-oracle` 已用宽时间窗 3-request、紧约束 4-request、最大路线时长
2-request 和 backward duration-slack 反例验证多 open-request、时间窗、容量、precedence
与 duration 资源。该 oracle 独立枚举路线，不调用 `RouteChecker`、`feasibleArc` 或外部实现。

### 5.7 双向 pricing

文件：`labeling/BidirectionalLabelingSolver.java`。

当前流程：

1. 从起点生成前向标签，直到队列空或触发限制。
2. 从终点生成后向标签，直到队列空或触发限制。
3. 按 merge node 和 backward open set 建索引。
4. 检查 completed、时间、载重和 open compatibility。
5. 合并路径并修正请求与 SR cut 对偶。
6. 直接复算路线约化成本进行 audit。
7. 只返回负约化成本路线，并按上限截断。

默认通过 `SolverConfig` 选择 static half-way 的强/强基线 `BIDIRECTIONAL_STATIC`。
论文 `Bi-St-SW` 对应 `BIDIRECTIONAL_STATIC_SW`：前向使用 strong dominance，后向使用
weak dominance。`BIDIRECTIONAL_FULL`、`FORWARD_ONLY`、`BACKWARD_ONLY` 保留为精确
交叉验证基线；所有策略共享同一 REF、merge 和 reduced-cost audit。

当前保护参数：

| 属性 | 默认值 | 当前影响 |
|---|---:|---|
| `pdp.pricing.strategy` | `BIDIRECTIONAL_STATIC` | 支持 FULL、STATIC-SS、STATIC-SW、DYNAMIC-SS、DYNAMIC-SW、FORWARD、BACKWARD |
| `pdp.pricing.timeLimitMs` | 20000 | 每个方向的标签时间预算 |
| `pdp.pricing.maxLabels` | 200000 | 每个方向的累计标签上限 |
| `pdp.pricing.mergeTimeLimitMs` | 8000 | merge 时间预算 |
| `pdp.pricing.maxMergePairs` | 30000000 | merge pair 上限 |
| `pdp.pricing.maxRoutesPerIter` | 500 | 返回 RMP 的路线数上限 |

触发前四种限制会破坏“没有负列”的证明；当前 `PricingResult` 会显式传播主终止原因、
全部触发限制、`exhaustive` 标志及标签/merge 统计。`maxRoutesPerIter` 截断也会返回
`ROUTE_RETURN_LIMIT`，不能伪装成完整定价。

STATIC 的论文边界合同：

```text
h = (start.ready + end.due) / 2
forward:  time <= h  才继续扩展
backward: latest > h  才继续反向扩展
merge:    forward.time > h，或 forward 已到 end depot
```

支配合同：

```text
strong: completed1 subset completed2, open1 subset open2
weak:   completed1 subset completed2, open1 == open2
Bi-St-SW: forward strong, backward weak
```

CLI 中 `--pricing=static` 表示 `Bi-St-SS` 基线，`--pricing=static-sw` 表示论文
`Bi-St-SW`。

跨过 `h` 的新标签先进入节点 dominance bucket，再保留为 merge candidate；它们不会
进入下一轮扩展队列。`PricingStats` 记录 strategy、halfway、accepted boundary labels、
forward merge candidates 以及真正扩展标签的时间范围。

### 5.8 NG 状态

文件：`labeling/NGRouteManager.java`。

当前实现把访问节点的邻域持续并入 critical set：

```text
critical' = critical union NG(node)
```

同时 pricing 的 pickup 枚举永久排除 `completed` 请求。因此它没有允许标准 ng-path
relaxation 所需要的受控重访；critical set 还可能因为访问某个邻近请求而禁止一个尚未
访问的请求。

更重要的是，该 EJOR 论文在结论中把“将双向 labeling 扩展到 ng-path relaxation”列为
未来研究，并明确指出这并不直接。当前注释把 NG 描述成论文 Section 4.1 的已实现部分，
这个归属不正确。

论文主线复现阶段应默认关闭 NG，并把它标记为独立实验功能。没有新的理论依据和
正确性测试前，NG 结果不得用作论文精确下界。

### 5.9 Subset-Row cuts

文件：

- `cuts/SubsetRowCut.java`
- `cuts/CutManager.java`

当前实现支持 `SR(U,l)` 系数：

```text
coefficient(route) = floor(|U intersect served(route)| / l)
rhs = floor(|U| / l)
```

pricing 前向在 pickup 计数，后向在 delivery 计数，并在 merge 时修正 double count。
这一基本方向与论文一致，约化成本 audit 在当前基线中为零。

与论文配置及性能实现的差异：

- 论文实验只使用 `l=2, |U|=3` 的 SR cuts。
- 当前 separator 已限制为三请求集合，默认最多保留 60 个 active SR cuts。
- 论文使用针对 SR parity resource 的 tailored dominance。
- 当前 elementary pricing 默认启用 tailored dominance：比较 `visits mod l`，并在候选
  支配标签更接近下一次 penalty 时用至多一次 `-sigma` 约化成本余量补偿。
- 完整 visit count 仍保留给 merge correction；NG/non-elementary 自动回退 conservative。
- 当前 60-cut 选择采用 violation 降序、request id 字典序稳定 tie-break；这是确定性工程
  规则，不声称是 Jepsen 原文规定的排序。
- robust arc row 的逐弧 coefficient、sense、master/pricing dual 和 DTI/PTI repair 已接入；
  rounded-capacity 与 2-path 已有确定性工程化 separation，论文随机 heuristic 参数仍未声称复现。

### 5.10 Branch-and-Price

文件：

- `branching/BranchNode.java`
- `branching/BranchingRule.java`
- `branching/BranchAndPrice.java`

当前支持车辆数、禁止弧、强制弧和请求 precedence。论文实际方案是：

1. 优先对车辆数分支。
2. 车辆数为整数后，对一个顶点集合的出流分支。
3. 不直接对单条弧分支，因为它会干扰 DTI/PTI。

所以当前 arc/precedence 分支不能视为论文 Section 2.4 的等价实现。

### 5.11 解提取与路线验证

文件：

- `solver/PDPTWSolver.java`
- `solver/RouteChecker.java`
- `solver/Solution.java`

默认非 B&P 路径不是整数主问题，而是：

1. 选取 LP 值大于 0.5 的互不重叠列。
2. 按成本扫描列池补齐未覆盖请求。
3. 用单请求路线兜底。

所以默认输出是 heuristic integer solution，不是由列生成自动证明的整数最优解。

`RouteChecker` 检查起终点、时间窗、容量、pickup-before-delivery 和最大路线时长；
`Solution.isFeasible` 进一步检查跨路线唯一覆盖和车辆数。

### 5.12 独立 MILP oracle

文件：`milp/src/ArcMilpSolver.java`。

它使用车辆索引弧变量建立紧凑 MILP，并独立验证：

- 每个请求唯一覆盖。
- pickup/delivery 同车。
- pickup-before-delivery。
- 时间窗和时间传播。
- 容量和载重传播。
- 路线起终点和连续性。
- 复算目标值。

MILP 的用途是给 tiny/small 实例提供独立最优值和可行路线，不能用于掩盖 pricing
正确性缺陷，也不能替代论文列生成算法本身。

## 6. 论文要求与当前代码差距矩阵

| 论文要求 | 当前实现 | 判定 | 主要修改位置 | 必须提供的证据 |
|---|---|---|---|---|
| set covering RMP + fleet row | 已实现 | 基本一致 | `MasterProblem` | tiny RMP primal/dual 对照 |
| pricing 找负列或证明不存在 | elementary exact mode 已有显式证书 | 已完成基础闭环 | `BidirectionalLabelingSolver`, `ColumnGenerationSolver` | 60 组 fixed-dual tiny oracle |
| 前向 `alpha=1` | 已实现 | 基本一致 | `ResourceExtensionFunction` | direct RC audit |
| 后向 `alpha=0` | 已实现 | 基本一致 | `ResourceExtensionFunction` | direct RC audit |
| 前向 DTI / 后向 PTI | robust dual 后分别构造修复矩阵 | 已实现基础闭环 | pricing 成本构造 | 自动 DTI/PTI 全弧检查 |
| strong/weak dominance | strong 为 completed/open 子集；weak 为 completed 子集、open 相等 | 已实现 | `Label.dominates` | dominance 合同与 exhaustive pricing |
| bounded bidirectional labeling | static/dynamic SS/SW 已实现，FULL/单向作为基线 | 基础实现完成 | `BidirectionalLabelingSolver` | 420 次 tiny pricing + n=12 对照 |
| static half-way | `h=(a0+b_end)/2`，跨界标签保留不扩展 | 已实现 SS/SW | `BidirectionalLabelingSolver`, `Verify` | 两策略均通过等号、pickup/delivery merge、early end 测试 |
| dynamic half-way | `BIDIRECTIONAL_DYNAMIC` / `_SW` 已实现 | 最终中点 merge 已完成单调边界审计；统计口径仍待论文级复现 | `BidirectionalLabelingSolver`, `SolverConfig`, `Verify` | 420 次 tiny pricing、动态边界合同、唯一负 RC 非仓库 merge 证书、AA30_12 对照 |
| merge conditions (4) | 已通过 tiny 多 open-request 验证 | 已完成基础验证 | `compatible`, `requiredBackwardOpen` | 60 组 dual x 7 策略 exhaustive test |
| merge reduced cost (5) | 请求、SR 和 robust repair 修正已实现 | 基本一致 | `mergeCorrection` | 701 条基线路线 + robust contract direct audit |
| SR `(l=2, |U|=3)` | triples、稳定 violation 排序、最多 60 rows | 论文配置已实现 | `CutManager`, `SubsetRowCut` | master coefficient + pricing parity test |
| SR tailored dominance | Jepsen Proposition 6 residue/slack；elementary 默认启用，NG 回退 conservative | 已实现并有双模式 oracle | `Label.dominates`, pricing stats/config | 3 dual x 7 strategies x 2 modes；exact min RC、FULL route set、17 条被支配路线删除、双 backend |
| robust arc row plumbing | 逐弧 coefficient、GE/LE sense、Phase-I、master dual、pricing arc cost | 已实现 | `CutManager`, `MasterProblem`, pricing | row order、dual sign、Phase-I、direct RC audit |
| rounded-capacity robust cuts | 确定性候选扩展、kappa(S)、delta+(S) row separation 已实现 | 已实现工程化版本 | `CutManager`, `MasterProblem`, pricing | robust separation contract 和跨实例回归 |
| 2-path robust cuts | 有序 `pred(S)\\S -> S -> succ(S)\\S` label-setting 与 deterministic separation 已实现 | 已实现工程化版本 | 同上 | 更完整的跨实例 separation 回归 |
| robust dual 后修复 DTI/PTI | forward DTI、backward PTI 和 merge repair 已实现 | 已实现基础闭环 | pricing cost preparation | 7 策略 exhaustive oracle、路线 RC 不变性 |
| 车辆数优先分支 | floor/ceil row、dual、pricing contribution 已接通 | 已实现最小闭环 | `BranchAndPrice`, `MasterProblem`, pricing | vehicle branch contract |
| 顶点集合出流分支 | deterministic `SET_OUTFLOW` candidate、floor/ceil、逐弧系数已接通 | 已实现真实多层 tiny 闭环 | `BranchingRule`, `BranchAndPrice` | branch/fixed-dual/multi-row coefficient contract；6-request SET_OUTFLOW -> vehicle child tree |
| 不对单弧直接分支 | 论文 exact selector 不再选择 ARC/PRECEDENCE | 已纠正 | `BranchAndPrice` | selector source audit |
| 节点上精确 CG | `CGStatus`/`PricingResult`/人工变量/版本门控已传播 | 已认证 row family 下有条件完成 | CG + pricing status | active-row root/down/up snapshots + exact tiny contracts |
| 完整 BCP 最优性判断 | `TreeStatus`、open/prune/globalLB/reason 已输出 | 代表性 tiny 树已闭合 | `BranchAndPriceResult`, `Solution` | 扩大非整数实例和论文统计覆盖 |
| robust cuts 后 SR cuts | robust separation 先于 SR separation | 已实现基础顺序 | cut loop | 节点级继承与全局有效性测试 |
| 全节点分离 cuts | 共享 manager，语义不清 | 部分实现 | B&P / CutManager | 节点继承与全局有效性测试 |
| 6 种 labeling 策略 | 六种论文策略均已接入，FULL 作为基线 | 结果已回归，论文级统计待补 | `SolverConfig`, pricing | 策略逐项运行和同 dual 对比 |
| 论文实验统计 | 统计很少 | 未实现 | pricing/CG/B&P result | 标签、支配、pricing time、nodes、cuts |

## 7. 必须优先修复的正确性问题

### 7.1 支配集合方向（Phase 2 已修复）

Phase 2 前 `Label.dominates` 的核心逻辑是：

```text
this.completed superset other.completed
this.open      superset other.open
this.ngCrit    superset other.ngCrit
```

论文 Rule 2、Rule 4 要求 `completed` 和 `open` 使用 subset。直观上，服务更少请求、
打开更少请求的标签拥有更多后续扩展自由，不是相反。

Phase 2 已完成以下修复与验证：

- forward time 比较保持 `<=`，backward latest-time 比较保持 `>=`。
- strong 使用 completed/open subset；weak 使用 completed subset、open equality；load 使用更小优。
- SR 在 elementary 模式使用 tailored dominance；experimental NG 状态仍采用保守相等，
  且 NG pricing 强制使用 conservative SR mode。
- 被支配标签标记为 inactive，queue poll 时不再扩展。
- 固定 strong/weak/duration dominance 反例和 60 组 dual x 7 策略 exhaustive pricing 全部通过。

### 7.2 pricing 完成性状态（Phase 1 已实现）

当前 `solvePricing()` 可能因为以下原因提前结束：

```text
FORWARD_TIME_LIMIT
FORWARD_LABEL_LIMIT
BACKWARD_TIME_LIMIT
BACKWARD_LABEL_LIMIT
MERGE_TIME_LIMIT
MERGE_PAIR_LIMIT
ROUTE_RETURN_LIMIT
```

`solvePricing()` 已从裸 `List<PricingRoute>` 改为 `PricingResult`，以下类型位于
`BidirectionalLabelingSolver` 内部，没有新增文件：

```text
enum PricingTermination {
  COMPLETE,
  FORWARD_TIME_LIMIT,
  FORWARD_LABEL_LIMIT,
  BACKWARD_TIME_LIMIT,
  BACKWARD_LABEL_LIMIT,
  MERGE_TIME_LIMIT,
  MERGE_PAIR_LIMIT,
  ROUTE_RETURN_LIMIT,
  INTERRUPTED,
  NUMERICAL_ERROR
}

class PricingResult {
  List<PricingRoute> routes
  PricingTermination termination
  boolean exhaustive
  boolean negativeColumnFound
  double bestReducedCost
  long forwardLabelsCreated
  long backwardLabelsCreated
  long forwardLabelsDominated
  long backwardLabelsDominated
  long mergePairsChecked
  double forwardSeconds
  double backwardSeconds
  double mergeSeconds
}
```

语义要求：

- 只要找到并真实插入负列，本轮 CG 可以加入列后继续。
- 只有 `routes` 中没有负列、`termination == COMPLETE` 且 Phase 2 exact oracle 已认证，才能用于无负列证明。
- `maxRoutesPerIter` 截断公开返回集合时触发 `ROUTE_RETURN_LIMIT`，`exhaustive=false`。
- `PricingResult` 保存所有触发限制；`termination` 是其中的主终止原因。
- 任何时间/标签/merge 限制导致的零列都必须使 CG 进入 `LIMITED`，不能进入 optimal。

### 7.3 CG 状态机和重求解

Phase 1 前存在三个 stale-state 场景：

1. 新 cuts 被加入，但没有新列，`improved=false` 导致退出，新增 cuts 从未被求解。
2. 最后一轮达到 `maxIterations` 时加入了列，但没有下一轮 RMP solve。
3. `addExistingColumn` 遇到重复路线直接返回，调用者仍把 `improved=true`。

Phase 1 已改成显式状态机：

```text
repeat:
  solve current RMP
  if infeasible: return RMP_INFEASIBLE

  separate currently enabled valid cuts
  if cuts added:
    continue  // 必须重新求解

  run pricing
  if negative columns actually inserted:
    continue

  if pricing completed with no negative column:
    return PRICING_COMPLETE

  return PRICING_LIMITED
```

`addExistingColumn` 必须返回 `boolean inserted`。只有真实插入至少一列时，CG 才认为
master 已改变。达到迭代上限后若 model version 已变化，CG 会补求一次最终 RMP，确保
`modelVersion == solvedVersion`。Phase 2 认证后，只有满足 elementary exact 门控的
`PRICING_COMPLETE` 才能升级为 `LP_OPTIMAL`。

### 7.4 RMP 值的数学含义

对最小化问题，未完成列生成的 RMP optimum 是在受限列集上的 LP 值。它通常高于完整
LP optimum，不能仅因为它小于某个 heuristic integer solution 就称为整数问题下界。

后续输出必须区分：

| 状态 | 可以声称什么 |
|---|---|
| `RMP_FEASIBLE` | 当前列池存在一个 LP 可行解 |
| `PRICING_LIMITED` | 当前 RMP 值，不是已证明的全局 LP bound |
| `PRICING_COMPLETE` | 当前定价搜索完整，但仍需检查 exact 模式、人工变量、cuts/NG/branch 和 RMP 版本门控 |
| `LP_OPTIMAL` | exact elementary pricing 已认证、无正人工变量、无 cuts/NG/branch row 时的容差修正 LP lower bound |
| `INTEGER_INCUMBENT` | 一个经验证的整数可行上界 |
| `OPTIMAL` | 全树关闭且所有用于剪枝的节点 bound 均由精确 CG 得到 |

### 7.5 分支闭环（历史问题与当前状态）

每个 branch row 必须同时具备：

1. 对已有列计算 master coefficient。
2. 在 RMP 中建立正确方向和 RHS 的行。
3. 提取该行 dual。
4. 把 dual 转换为 pricing 的弧约化成本贡献或网络限制。
5. 若弧成本变化破坏 DTI/PTI，则修复前后向成本矩阵。
6. 对新生成路线重新计算相同行系数。

当前车辆数和 `SET_OUTFLOW` 已完成上述六步的最小数学接线：已有列系数、RMP 行、branch
dual、pricing 弧贡献、DTI/PTI repair 和新路线 direct audit。`verify.bat --tiny-bp` 已同时
覆盖 no-cuts 与 active SR/robust rows 的 root-fractional child tree；robust row exact gate
同时要求 validity 与 pricing-dual capability。仍然不能据此声称完整 BCP，因为默认 cut
配置下的更大非整数树和论文全量 strategy/workload 尚未覆盖。旧
`ARC_*`/`PRECEDENCE` 只属于兼容模式。

### 7.6 `Verify` 的证据级别（Phase 2 已扩展）

Phase 1 后 `Verify` 检查：

- 已返回负路线的 merge reduced-cost audit。
- 以 `1e-7` 容差统计正人工变量数量和质量。
- pricing/CG termination reason 和全部触发限制。
- `modelVersion == solvedVersion`，并区分 current RMP objective 与 proven lower bound。
- 只有 proven lower bound 才与 trivial/heuristic UB 比较。
- heuristic 路线是否可行。
- PASS/LIMITED/FAIL 与进程退出码 `0/2/1`。

`Verify --tiny-oracle` 现已检查：

- 5 个 `n <= 4` 内存实例的全部 elementary feasible routes。
- 60 组固定 dual x 7 种策略的 oracle 最小约化成本与 labeling 结果。
- 743 条返回路线的可行性、原始成本、约化成本和重复情况。
- duration-only binding 与 backward duration-slack 反例，锁定完整路线统一复查
  `maxRouteDuration`，且不能把终点调度 slack 误作实际路线时长。
- 容差反例：真实最小约化成本位于 `[-1e-6,0)` 时，pricing 可按合同不返回该列。
- 全路线 master 与 CG objective 对照，两者均为 `18.000000000`。

它仍没有证明 branch row dual 闭环或 B&B 全树关闭。文件算例的 `LIMITED` 继续表示
“没有获得证明”，不是 correctness PASS。

由于 pricing 只返回 `rc < -1e-6` 的路线，认证下界不是未修正的 RMP objective，而是：

```text
certifiedLowerBound = currentRmpObjective - numVehicles * 1e-6
```

该式来自 fleet 上限：任一完整 LP 解最多使用 `K` 条真实路线，每条遗漏路线的负约化
成本幅度小于 `1e-6`。若 cuts、NG、branch rows、正人工变量或 stale RMP 任一存在，
此证书关闭。

## 8. 目标状态和正确性合同

### 8.1 结果状态必须分层

为避免随意新增文件，结果枚举和结果类放在其所属现有类中：

| 所属类 | 建议嵌套类型 |
|---|---|
| `BidirectionalLabelingSolver` | `PricingTermination`, `PricingResult`, `PricingStats` |
| `ColumnGenerationSolver` | `CGStatus`, 扩展 `CGResult` |
| `MasterProblem` | `MasterStatus`, `RowDuals`, `ModelVersion` |
| `BranchAndPrice` | `TreeStatus`, 扩展 `BranchAndPriceResult` |
| `PDPTWSolver` / `Solution` | 对外 `SolveStatus` 和 bound/incumbent 字段 |

建议状态层次：

```text
Pricing:
  NEGATIVE_FOUND
  COMPLETE_NO_NEGATIVE
  INCOMPLETE_LIMIT
  ERROR

CG:
  PRICING_COMPLETE
  LP_OPTIMAL
  PRICING_LIMITED
  ITERATION_LIMIT
  RMP_INFEASIBLE
  NUMERICAL_ERROR

B&P:
  OPTIMAL
  FEASIBLE_TIME_LIMIT
  FEASIBLE_NODE_LIMIT
  NO_INCUMBENT_TIME_LIMIT
  ROOT_INFEASIBLE
  INCOMPLETE_NODE_RELAXATION
  NUMERICAL_ERROR
```

### 8.2 model version 合同

`MasterProblem` 每次加入列、cut 或 branch row 时递增 `modelVersion`。每次成功 solve 后记录
`solvedVersion`。

必须始终满足：

```text
solution is current  <=>  solvedVersion == modelVersion
```

`getSolution`、`getObjectiveValue` 和 dual getters 在版本不一致时应拒绝返回，或返回明确
的 stale 状态。这样可从结构上消除“加列/加 cut 后返回旧解”。

### 8.3 定价合同

对于给定实例、RMP dual、active cuts 和 branch rows：

- 每条返回路线必须完整可行。
- 返回的 `cost` 必须等于逐弧原始成本和。
- 返回的 `reducedCost` 必须等于所有 master rows 直接计算的 reduced cost。
- 若结果声称 `COMPLETE_NO_NEGATIVE`，tiny exhaustive oracle 不得找到更小于零的路线。
- 若任一保护上限触发，结果必须是 incomplete。
- exact mode 不得启用未经证明的 NG relaxation。

### 8.4 CG 合同

- `LP_OPTIMAL` 必须建立在最后一次 RMP 已求解且 exact pricing complete/no-negative 上。
- 新列或新 cut 加入后必须再次求解。
- 返回 solution 长度必须等于 solved model 的列数。
- 所有正人工列阈值使用数值容差，例如 `> 1e-7`，不能用 `> 0.5`。
- `objectiveValue` 只有在 `LP_OPTIMAL` 时才标为 node lower bound。

### 8.5 B&P 合同

- 只用 exact node lower bound 进行 bound pruning。
- incomplete 节点不能被当作已完成或用于证明 optimal。
- `OPTIMAL` 要求 open queue 为空、每个被处理节点都精确或被合法剪枝、incumbent 可行。
- 达到 time/node limit 时，即使有 incumbent，也只能返回对应 `FEASIBLE_*_LIMIT`。
- 每个 child 的可行域并集必须覆盖 parent 的整数可行域，且交集符合分支定义。

## 9. 分阶段继续复现路线

后续 Agent 必须按顺序实施。前一阶段验收未通过，不进入后一阶段。

### Phase 0：冻结基线和证据口径

状态：`DONE`（2026-07-22）。历史 PASS 误判命令和独立 MILP 基线已记录。

目标：在修改核心算法前，保证已有成功与失败行为都可重复。

修改文件：

- `README.md`：本文档即基线说明。
- `Verify.java`：增加明确模式和摘要，不修核心算法。
- `Diag.java`：输出 termination reason 和关键计数占位。
- `SolverConfig.java`：集中记录所有保护上限。

实施要求：

1. 保留 `AA30_12.ll` 默认列生成和 MILP 命令。
2. 保留“max CG iterations = 1 仍 PASS”的负面回归，修复验证器后应转为 LIMITED/FAIL。
3. 将测试环境、CPLEX 版本、线程数和 JVM 参数输出到日志。
4. 对 solution 输出增加 `SolveStatus`，暂时可以标记为 `UNVERIFIED_CG`。
5. 不修改目标函数或实例数据。

验收：

- `build.bat` 成功。
- 默认 `AA30_12.ll` 路线仍可行且目标为 `421.69942981` 附近。
- MILP 仍返回 gap 0。
- 负面回归可以稳定重现。

### Phase 1：完成状态传播和 CG 状态机

状态：`DONE`（2026-07-22）。当前只证明状态传播和 RMP 同步正确，不证明 pricing exact。

目标：先消除“截断被当成 optimal”和 stale RMP，再动标签逻辑。

修改地图：

| 文件 | 方法/区域 | 修改 |
|---|---|---|
| `BidirectionalLabelingSolver.java` | `solvePricing` | 返回 `PricingResult`，记录所有限制 |
| `ColumnGenerationSolver.java` | `solve` | 改为显式状态机 |
| `ColumnGenerationSolver.java` | `addExistingColumn` | 返回 `boolean` |
| `MasterProblem.java` | add/solve/getters | 增加 model/solved version |
| `PDPTWSolver.java` | 输出 | 区分 current RMP、LP bound、incumbent |
| `Solution.java` | 字段和 `toString` | 增加状态、lower bound、gap 是否已证明 |
| `Verify.java` | 判定 | incomplete pricing 不得 PASS 为精确 |

CG 伪代码：

```text
while iteration < limit:
  solve RMP
  assert solvedVersion == modelVersion

  cuts = separate
  if insert(cuts) > 0:
    continue

  heuristic = optional heuristic pricing
  if insert(heuristic.negativeRoutes) > 0:
    continue

  exact = exact pricing
  if insert(exact.negativeRoutes) > 0:
    continue

  if pricing.exhaustive:
    return PRICING_COMPLETE
  return PRICING_LIMITED

return ITERATION_LIMIT
```

注意：Phase 1 可以暂时只有一个 pricing backend，但必须正确报告 incomplete。

测试：

- `maxIterations=1` 且找到负列时返回 `ITERATION_LIMIT`，不能 `LP_OPTIMAL`。
- merge timeout 设为 1 ms 时返回 `PRICING_LIMITED`。
- 新 cut 且无新列时必须再次调用 RMP。
- 重复列不得让循环假进展。
- `solution.length` 与 solved column count 一致。

验收：

- 不再存在已知 `Verify` 假 PASS。
- 所有退出路径都有明确状态。
- 日志能回答“为何停止”和“最后 RMP 是否对应当前模型”。

已执行回归：

```powershell
& .\verify.bat PDPTW_instances\RC\AA30_12.ll

& java '-Dpdp.cg.maxIterations=1' `
  '-Dpdp.pricing.maxRoutesPerIter=100' `
  -cp $cp pdp.Verify PDPTW_instances\RC\AA30_12.ll

& java '-Dpdp.pricing.maxLabels=200000' `
  '-Dpdp.pricing.timeLimitMs=20000' `
  '-Dpdp.pricing.maxMergePairs=1' `
  -cp $cp pdp.Verify PDPTW_instances\RC\AA30_12.ll
```

三组均返回 `LIMITED`/退出 2，且最终 `modelVersion == solvedVersion`；迭代上限和
merge 截断不再伪装成 PASS。由于 dominance 尚未修复，`lowerBoundProven` 当前被保守
门控为 `false`。

### Phase 2：恢复精确 elementary pricing 基础

状态：`DONE`（2026-07-22）。elementary pricing 已通过独立 tiny exhaustive oracle；
该结论不覆盖 cuts、NG、branch rows 或任何受限 pricing 运行。

目标：在不使用 NG、不使用 cuts、不使用 branch rows 的情况下，让 pricing 对 tiny 实例
与 exhaustive enumeration 完全一致。

修改地图：

| 文件 | 修改 |
|---|---|
| `Label.java` | strong dominance 改为正确 subset 关系 |
| `ResourceExtensionFunction.java` | 明确 forward/backward 资源语义和 direct checks |
| `BidirectionalLabelingSolver.java` | 清理被支配队列标签、增加完整统计 |
| `PDPTWInstance.java` | 输入验证和安全弧 API |
| `Verify.java` | 内嵌 tiny route enumerator 和 pricing oracle |
| `Diag.java` | 打印 best direct RC 与 best labeling RC |

exact mode 规则：

- `ngManager == null`。
- 无任意时间/标签/merge 上限，或上限足够大且未触发。
- 使用所有安全可行弧。
- 每个请求最多服务一次。
- 返回最小约化成本路线，或证明不存在负路线。

tiny oracle 建议放在 `Verify.java` 的私有静态帮助类中，不新增文件。它对 `n <= 6`
枚举所有满足 pairing、precedence、time window、capacity 的 elementary 路线，并计算：

```text
original cost
served request mask
direct reduced cost
```

必须测试的支配反例：

- 同节点、同 open，`S1 subset S2` 且资源不差，L1 应支配 L2。
- 反向集合关系不能支配。
- forward time 更晚不能支配。
- backward latest time 更早不能支配。
- rc 更大不能支配。
- open subset 改变 load 时，状态语义仍一致。

验收：

- 至少 20 组固定 dual 的 tiny pricing 与 exhaustive oracle 最小 RC 一致。
- 所有返回路线 direct reduced-cost audit 为零误差。
- FULL、STATIC-SS、STATIC-SW、DYNAMIC-SS、DYNAMIC-SW、FORWARD_ONLY、BACKWARD_ONLY 已交叉验证。
- `AA30_12` 允许受限运行，但不能因性能限制声称 exact。

已完成证据：

```text
wide 3-request:              111 feasible routes
tight 4-request:              15 feasible routes
duration 2-request:            1 feasible route
backward duration-slack:       1 feasible route
backward duration-dominance:   3 feasible routes
fixed dual cases:             60 / 60 passed
pricing strategies:            7
pricing runs:                420, 0 failures
returned routes:             743 audited
full-master obj:     18.000000000
seven-strategy CG:   18.000000000
certified LB:        17.999997000
```

同时修复了 merge 后遗漏 `maxRouteDuration` 复查的问题。Phase 2 当时的 FULL 默认运行
会因 `ROUTE_RETURN_LIMIT` 返回 `PRICING_LIMITED`；Phase 3 切换到 STATIC 后最终 pricing
可完成，但默认 cuts/NG 仍使 LP 证书门控关闭。

### Phase 3：实现论文 bounded bidirectional half-way

状态：`STATIC SS/SW + DYNAMIC SS/SW + SINGLE-DIRECTION DONE`（2026-07-23）。

目标：保持 static/dynamic half-way 的最小约化成本不变，并记录可解释的工作量统计。

修改文件：

- `SolverConfig.java`
- `Main.java`
- `BidirectionalLabelingSolver.java`
- `Verify.java`
- `Diag.java`

当前 `BidirectionalLabelingSolver` 已提供嵌套枚举：

```text
PricingStrategy:
  BIDIRECTIONAL_FULL
  BIDIRECTIONAL_STATIC
  BIDIRECTIONAL_STATIC_SW
  BIDIRECTIONAL_DYNAMIC
  BIDIRECTIONAL_DYNAMIC_SW
  FORWARD_ONLY
  BACKWARD_ONLY

Label.DominanceMode:
  WEAK
  STRONG
```

静态 half-way：

```text
h = (startDepot.ready + endDepot.due) / 2
```

实现细节：

- 前向标签从 `time <= h` 的状态继续扩展。
- 跨过 `h` 的新标签保留为 merge candidate，但不再继续扩展。
- 后向标签从 `latest > h` 的状态继续反向扩展。
- 跨过边界的标签保留用于 merge。
- 直接到达终点的前向完整路线不能丢失。
- merge 使用论文 (4a)-(4c) 和 half-way candidate test，避免重复生成同一路线。

动态 half-way：

- forward queue 按 `time` 非递减，backward queue 按 `latest time` 非递增。
- 每次从当前未处理 active labels 较少的一侧取标签；相等时取 forward。
- 初始边界为 `H_F=end.due`、`H_B=start.ready`；扩展后按 `H_B=max(H_B,min(F.res,H_F))`
  和 `H_F=min(H_F,max(B.res,H_B))` 收紧。
- 因边界收紧而越界的 active label 仍会被 poll，但不再扩展，并参与边界统计；被
  dominance retire 的 inactive label 不参与边界更新。
- 最终 merge 只接受 `H_B <= H <= H_F` 的 overlap 区间，并使用其中点。
- 规则依据项目已取得的 Tilk et al. (2017) 原文；dynamic 的 dominance/queue 统计仍是
  当前实现口径，不宣称复现论文未公开的内部批处理细节。

动态模式至少记录：

```text
halfway initial value
halfway final value
halfway adjustment count
forward queue size over time
backward queue size over time
forward/backward processed labels
```

验收：

- static/dynamic 与 Phase 2 exhaustive oracle 的最小 RC 一致。
- 每条路线最多输出一次，或明确通过 column dedup 去重。
- `n <= 6` 上七种策略均与 oracle 一致。
- `AA30_12` 上统计能证明标签确实在 half-way 停止，而不是完整扩展后再过滤。

STATIC、DYNAMIC 与单向基线已完成证据：

```text
tiny fixed duals: 60 cases x 7 strategies = 420 pricing runs, 0 failures
dynamic contracts: 1066 direction selections, 130 ties, 422 boundary updates,
                   323 retained boundary labels
boundary cases:   SS/SW 均通过 forward t==h、backward latest==h、pickup merge、
                  delivery merge、early end closure
tiny full master: 18.000000000
all five CG modes:18.000000000, certified LB 17.999997000
AA30_12 FULL:     421.69942981, exact without cuts/NG, model 700/700
AA30_12 STATIC-SS:421.69942981, exact without cuts/NG, model 580/580
AA30_12 STATIC-SW:421.69942981, exact without cuts/NG, model 580/580
AA30_12 DYNAMIC-SS:421.69942981, exact without cuts/NG, model 610/610
AA30_12 DYNAMIC-SW:421.69942981, exact without cuts/NG, model 584/584
AA30_12 FORWARD:  421.69942981, exact without cuts/NG, model 580/580
AA30_12 BACKWARD: 421.69942981, exact without cuts/NG, model 557/557
```

STATIC-SW + cuts/NG 的最后一次 pricing 统计为：forward `1867/6351`、backward
`83/600`、merge pairs `7433`、boundary accepted `3000/413`。同一默认预算下 FULL
最后一次为 forward `3101/6369`、backward `3558/6330`、merge pairs `35478`，并因
返回路线限制保持 `PRICING_LIMITED`。这些是单次实时观测，不替代完整论文实验。

### Phase 4：完成 cuts 闭环

目标：保留已完成的论文 SR 配置，随后实现 robust cuts 和 DTI/PTI 修复。

#### Phase 4A：SR cuts

修改文件：

- `SubsetRowCut.java`
- `CutManager.java`
- `Label.java`
- `ResourceExtensionFunction.java`
- `BidirectionalLabelingSolver.java`
- `MasterProblem.java`
- `Verify.java`

要求：

1. 论文模式只枚举 `l=2, |U|=3`。
2. 最多保留论文实验使用的 60 个 SR cuts，选择规则稳定可重复。
3. forward 在相关 pickup 上更新 parity resource。
4. backward 在相关 delivery 上更新 parity resource。
5. merge 按 open requests 修正 double count。
6. direct route coefficient 与标签累计 coefficient 完全一致。
7. elementary pricing 默认使用 Jepsen tailored dominance；保留 `CONSERVATIVE` 对照模式，
   NG/non-elementary 强制回退 conservative，不把 elementary 证明外推到 NG。

SR 测试：

- 对每个三请求集合枚举所有 served mask，校验 master coefficient。
- 构造前后向部分路径，校验 transition adjustment。
- 枚举所有 merge open mask，校验 merge correction。
- 比较有/无 SR 时同一路线原始 cost 不变、reduced cost 按 dual 正确变化。
- cut 加入后 CG 必须重求 RMP。

#### Phase 4B：robust cuts

状态：`ROBUST ARC ROW + PHASE-I + DTI/PTI PRICING DONE`，`RCI/2-PATH SEPARATION DONE`
（2026-07-23）。

论文使用：

- rounded-capacity cuts。
- 2-path cuts。

这些行的 route coefficient 是路线穿越某个 cut-set 的弧流。当前已在原有类中实现：

- `CutManager.RobustRow` 保存有向弧 coefficient、GE/LE sense、rhs 和 signed dual `omega`；
  数学重复判定忽略 row id/family，只比较 sense、rhs 和弧 coefficient。
- `MasterProblem` 将 robust rows 放在 SR rows 之前，并同步所有 SR/branch row offset。
- `Column` 仍通过节点序列逐弧动态计算系数，不复制路线对象。
- artificial feasibility column 的 robust coefficient 为 0。
- 每条 robust row 在 LP 装配时获得一个不进入 Column 池的局部 Phase-I 变量；GE 行系数
  为 `+1`、LE 行为 `-1`。正 Phase-I 质量会传播到 CGResult、solver 输出和 B&P 证书门控。

robust row dual 形成弧成本贡献。当前已完成：

1. 构造原始 forward/backward reduced-cost matrix。
2. 检查 DTI/PTI 违反量。
3. 按论文方式在 pickup/delivery 入出弧间转移成本，分别修复 DTI 和 PTI。
4. 证明任意完整可行路线的总 reduced cost 在修复前后不变。
5. merge correction 同时纳入修复量。

当前已完成的 separation：

- rounded-capacity 的 `kappa(S)`、候选集合生成和确定性 separation。
- 2-path 的 ordered PDPTW feasibility test 和 deterministic separation。

当前 separation 的边界：候选构造固定为零随机扰动、最小 fractional outflow 扩展、flow>3 停止、
active robust row cap=60、ordered label-setting 状态上限=500000。它是可重复的工程化实现，
不是论文没有唯一给出的随机参数的声称复现；达到状态上限时保守跳过该候选，不把有限搜索当作
不可行性证明。

验收：

- 自动遍历所有相关 `i,j,k`，forward DTI 和 backward PTI 违反数为 0。
- tiny 所有完整路线修复前后 reduced cost 相等。
- strong dominance 与 exhaustive oracle 结果一致。
- robust cuts 先于 SR cuts 分离。

现有测试已通过：directed arc coefficient、GE/LE dual sign、robust-before-SR row offset、
Phase-I 可行性与消除、forward DTI、backward PTI、tiny 所有完整路线 repair 不变性、
merge repair，以及 7 种 pricing 对 exhaustive oracle 的最小 reduced cost。

### Phase 5：按论文重做 branching 闭环

目标：exact path 不再使用当前 arc/precedence 分支，改为论文的层级分支。

修改文件：

- `BranchingRule.java`
- `BranchNode.java`
- `BranchAndPrice.java`
- `MasterProblem.java`
- `BidirectionalLabelingSolver.java`
- `CutManager.java`
- `Verify.java`

分支 1：车辆数。

```text
z = sum_r lambda_r
left:  z <= floor(z*)
right: z >= ceil(z*)
```

其 row dual 对每条真实路线产生相同 coefficient 1，必须进入 pricing route reduced cost。

分支 2：顶点集合出流。

```text
x(delta+(S)) = sum_r b_Sr lambda_r
left:  x(delta+(S)) <= floor(value)
right: x(delta+(S)) >= ceil(value)
```

其中 `b_Sr` 是路线从 `S` 到 `V\S` 的出弧次数。该 row dual 是弧成本贡献，应复用
Phase 4B 的 robust-row 和 DTI/PTI 修复机制。

当前 `ARC_FORBID`、`ARC_FORCE`、`PRECEDENCE`：

- 可以暂时保留枚举值以便旧日志读取。
- 不得在论文 exact mode 中选择。
- 在测试完成后再决定是否作为明确标记的 experimental mode 保留。

branch partition 测试：

- 枚举 tiny 所有整数可行路线集合。
- 每个 parent integer solution 必须恰好进入一个 child，或按分支边界允许的定义验证。
- 两 child 不得共同排除 parent 的合法整数解。
- child RMP 中已有列和新列使用同一 coefficient 函数。
- branch dual direct reduced-cost audit 必须为零。

验收：

- exact mode 日志只产生 vehicle-count 或 set-outflow branch。
- 每个节点 CG 状态为 `LP_OPTIMAL` 才允许 bound prune。
- tiny B&P 与 MILP objective 和 infeasibility 状态一致。

### Phase 6：完成 Branch-Cut-and-Price 生命周期

目标：把已有“实验性树搜索”提升为可以严格报告状态的 BCP。

主要修改：

1. 根节点和每个 child 使用同一个明确的全局 column identity。
2. 人工列按请求 ID 去重，子节点不重复添加。
3. 父节点列池作为 seed，但 child RMP 重新计算所有 cut/branch coefficient。
4. 全局有效 cuts 可继承；节点局部 row 必须明确 owner。
5. cuts 在所有 B&B 节点按论文顺序分离。
6. 节点 incomplete 时停止最优性证明或改用安全策略，不能剪枝。
7. incumbent 必须通过 `Solution.isFeasible` 和直接目标复算。
8. best-bound queue 中的 bound 必须来自已求解 child，不得只复制 parent bound 后误用。
9. root 也计入 processed node 统计，统一节点计数口径。
10. tree 结束原因单独记录。

历史版本的 `BranchAndPriceResult.optimal` 已由 `TreeStatus` 取代，并同时输出：

```text
incumbent objective
global proven lower bound
relative gap, only when both bounds valid
open node count
processed node count
exact node count
incomplete node count
termination reason
```

验收：

- `n <= 8` 的多个实例与 MILP gap 0 objective 一致。
- 故意设置 node/time limit 时返回 `FEASIBLE_*_LIMIT`，不返回 optimal。
- 故意设置 pricing limit 时返回 `INCOMPLETE_NODE_RELAXATION`。
- open queue 清空且所有节点合法处理后才返回 `OPTIMAL`。

### Phase 7：性能优化和论文 labeling 策略

只有 Phase 0-6 全部通过后才能进行本阶段。性能优化不得改变 exact 结果。

需要支持论文六种策略：

| 策略 | 方向 | half-way | forward dominance | backward dominance |
|---|---|---|---|---|
| `Fw-S` | forward | 无 | strong | 无 |
| `Bw-S` | backward | 无 | 无 | strong |
| `Bi-St-SW` | 双向 | static | strong | weak |
| `Bi-St-SS` | 双向 | static | strong | strong |
| `Bi-Dy-SW` | 双向 | dynamic | strong | weak |
| `Bi-Dy-SS` | 双向 | dynamic | strong | strong |

截至 2026-07-23，六种论文命名策略以及 FULL 基线均已由现有 solver 接入；dynamic
策略通过 tiny oracle，但批量 dominance 的性能统计仍待单独复现。

性能优化顺序：

1. 只扩展 `instance.isFeasibleArc(i,j)` 为真的弧。
2. 被新标签支配的旧标签同时从 active queue 标记失效。
3. 按 `(node, open mask, SR state)` 建更细 dominance bucket。
4. 缓存 `BitSet` hash/key，减少 getter clone。
5. 路径使用 predecessor 链，完成路线时再展开，避免每次复制 `List<Integer>`。
6. merge 按 node、open mask、time/load 范围建立索引。
7. heuristic pricing 先找少量负列，失败后必须调用 exact pricing。
8. RMP 使用持久 CPLEX 模型、增量加列/加行和 basis warm start。
9. 列系数改为稀疏表示，避免每次构造完整 dense matrix。
10. 在不破坏定价证明的前提下实施安全 arc elimination。

每项优化必须使用同一组 fixed-dual pricing cases 做前后对照：

```text
best reduced cost identical
negative/no-negative decision identical
returned route feasible
direct reduced-cost audit clean
label counts recorded
runtime recorded
```

### Phase 8：论文实验复现

目标不是只给一个最优值，而是复现论文对 labeling 策略的比较口径。

实验层次：

1. 同一 dual 的 pricing-only 对照：六种策略解同一个 ESPPRC。
2. root LP 对照：不同策略各自完成完整 root CG。
3. full BCP 对照：记录整个树。
4. 原始实例和 reversed 实例。
5. RC、RC+、LL 及对应 reversed groups。

每次 pricing 至少记录：

```text
instance
group
CG iteration
B&B node
strategy
RMP objective before pricing
best reduced cost
pricing termination
forward labels created/processed/dominated
backward labels created/processed/dominated
merge pairs checked
forward/backward/merge time
columns returned/inserted
active robust cuts
active SR cuts
half-way initial/final/adjustments
```

每个实例至少记录：

```text
root LP bound and status
incumbent
proven lower bound
gap
processed nodes
pricing calls
total columns
robust cuts
SR cuts
total time
termination reason
```

不能混用的口径：

- 历史结果与本次实时结果。
- heuristic incumbent 与 proven optimum。
- incomplete RMP value 与 exact LP bound。
- 不同线程数、CPLEX 版本或不同保护上限下的时间。
- 原始节点 ID 与内部 index。

## 10. 测试和验收矩阵

测试优先复用现有入口，不随意增加测试文件：

- `Verify.java`：算法级 correctness、自测和 tiny oracle。
- `Diag.java`：单实例诊断与统计。
- `LPSolverTest.java`：LP primal/dual。
- `RouteChecker.java` 和 `Solution.isFeasible`：最终路线检查。
- `ArcMilpSolver.java`：独立最优值 oracle。

后续可给 `Verify` 增加参数模式，例如：

```text
--self-test
--parser-test
--route-test
--rmp-test
--pricing-test
--cut-test
--branch-test
--cg-test
--bcp-test
--instance=<path>
--exact
```

这些模式放在现有 `Verify.java`，不要为每个测试创建新的 Java 文件。

### 10.1 输入解析测试

必须覆盖：

- 合法 Li & Lim 9 列格式。
- 项目内 RC 转换格式。
- pickup 在 delivery 前后不同文件顺序。
- 原始 ID 不连续。
- 缺失 delivery。
- 一个 delivery 指向不存在 pickup。
- pickup/delivery 需求不互为相反数。
- 请求需求超过容量。
- `ready > due`。
- 车辆数、容量或 header 字段非法。

验收：

- 合法输入形成稳定内部编号。
- 非法输入抛出带文件和节点信息的明确异常。
- 不再静默使用 `pickupOf - 1` 掩盖错误配对。

### 10.2 路线可行性测试

构造并检查：

- 单请求合法路线。
- delivery-before-pickup。
- pickup 或 delivery 重复。
- delivery 缺少 pickup。
- 容量上溢和负载小于零。
- 时间窗迟到。
- 路线不从 start 开始。
- 路线不在 end 结束。
- 最大路线时长违反。
- 两条路线重复服务同一请求。
- 请求 pickup 和 delivery 被拆到两辆车。

### 10.3 LP solver 测试

`LPSolverTest` 必须包含：

- GE、LE、EQ 混合约束。
- 正、负 RHS 规范化。
- feasible optimum。
- infeasible。
- bounded/unbounded 状态。
- 退化基。
- CPLEX 与 fallback primal、objective、dual 对照。
- 请求行 dual 非负、fleet/cut LE row dual 非正的符号检查。

fallback 不得在 unbounded 时返回 `optimal=true`。

### 10.4 RMP 测试

使用 2-4 请求 tiny 实例和手工列池：

- 覆盖行系数。
- fleet coefficient。
- artificial coefficient 和 penalty。
- SR row coefficient。
- robust row coefficient。
- branch row coefficient。
- 加列前后 model version。
- 加 cut 前后 model version。
- stale solution getter 防护。
- direct reduced cost 与 `c - A^T dual` 一致。

### 10.5 pricing exhaustive oracle

对 `n <= 6`：

1. exhaustive enumerator 生成全部 elementary feasible routes。
2. 随机但固定 seed 生成多组请求 dual 和 fleet dual。
3. 对每组 dual 计算 oracle 最小 reduced cost。
4. 当前已验证 FULL、Fw-S、Bw-S、Bi-St-SS、Bi-St-SW、Bi-Dy-SS 和 Bi-Dy-SW；
   dynamic 另有最终 boundary merge 专项路线证书。
5. 比较最小 reduced cost 和 negative/no-negative 判断。

建议容差：

```text
route feasibility: exact logical checks + 1e-7 numeric tolerance
cost equality: 1e-8 for direct sums
reduced cost audit: 1e-7 on tiny tests
RMP objective: 1e-7 or solver-aware tolerance
```

不能只检查“返回过某条负路线”。必须检查 oracle 的最小值没有被错误支配或 merge 遗漏。

### 10.6 dominance 测试

除固定反例外，对 tiny labeling 生成的同节点标签做自动测试：

- 若 `L1.dominates(L2)`，枚举 L2 的所有可行 completion。
- 对每个 completion，验证 L1 存在不差的可行 completion。
- 对 weak 和 strong dominance 分别测试。
- cuts 激活后测试 tailored dominance。

这是发现错误集合方向和 resource omission 的最直接办法。

### 10.7 half-way 测试

- `h` 恰好等于某标签时间。
- 标签一步扩展跨过 `h`。
- 最优路线在 pickup 处 merge。
- 最优路线在 delivery 处 merge。
- 最优路线可由 forward 直接闭合。
- 多个 compatible label pairs 生成同一路线。
- 极端不对称时间窗下 dynamic half-way 调整。

验收不仅比较目标，还要验证 forward/backward 的实际扩展范围遵守边界。

### 10.8 SR cut 测试

对 `U={a,b,c}, l=2`，全部 8 个 served masks 的 coefficient 应为：

| 服务数量 | coefficient |
|---:|---:|
| 0 | 0 |
| 1 | 0 |
| 2 | 1 |
| 3 | 1 |

还要测试：

- forward pickup visit parity。
- backward delivery visit parity。
- forward/backward 都计数时的 merge correction。
- dual `sigma <= 0` 时 reduced-cost contribution 符号。
- violated cut separation。
- 非 violated cut 不添加。
- duplicate cut 不重复添加。
- 60-cut 上限和稳定选择顺序。

### 10.9 robust cut 与 DTI/PTI 测试

每加入一组 robust arc dual：

1. 生成未修复 forward/backward matrix。
2. 统计 DTI/PTI 违反数量和最大违反量。
3. 应用修复。
4. 再次统计，违反数量必须为零。
5. 枚举所有 tiny 完整路线，修复前后总 reduced cost 必须相同。
6. strong dominance pricing 与 exhaustive oracle 一致。

### 10.10 branch 测试

车辆数分支：

- parent fractional vehicle count 为 `2.4` 时 child 为 `<=2` 与 `>=3`。
- 已有列和新列 coefficient 均为真实路线 1、人工列 0。
- dual 进入每条真实 pricing route。

集合出流分支：

- 手工路线逐弧计算离开 `S` 的次数。
- child row coefficient 与 pricing arc contribution 一致。
- 两个 child 对 tiny integer solutions 构成正确 partition。
- branch arc dual 经 DTI/PTI 修复后路线 reduced cost 不变。

### 10.11 CG 测试

必须覆盖所有退出状态：

- `LP_OPTIMAL`。
- `PRICING_LIMITED`。
- `ITERATION_LIMIT`。
- `RMP_INFEASIBLE`。
- `NUMERICAL_ERROR`。

特殊回归：

- pricing 返回负列且达到迭代上限，不得返回旧 objective 为 final bound。
- pricing 返回的全部路线都重复时，不得无限循环。
- 加 cut 后必须多一次 RMP solve。
- exact pricing complete/no-negative 才结束。
- 人工列只要大于容差就不能声称 real RMP feasible。

### 10.12 BCP 测试

- 根 LP 整数且 exact：可直接 optimal。
- 根 LP 整数但 pricing incomplete：不能 optimal。
- 有 incumbent 但 time limit：`FEASIBLE_TIME_LIMIT`。
- 无 incumbent 且 time limit：`NO_INCUMBENT_TIME_LIMIT`。
- node limit。
- child infeasible。
- bound prune。
- open tree 清空。
- 节点继承列无重复人工列。
- 每个 incumbent 独立复核。

### 10.13 端到端 oracle 层次

| 规模 | Oracle | 用途 |
|---|---|---|
| `n <= 6` | exhaustive route enumeration | pricing、RMP、cuts、branch 精确单测 |
| `n <= 12` | `ArcMilpSolver` gap 0 | 最终整数 objective 和路线验证 |
| 中大实例 | exact CG/BCP 自身证书 | 性能和论文实验，不以 MILP 超时否定算法 |

## 11. 不变量、失败状态和日志要求

### 11.1 数据不变量

- 每个 request 恰有一个 pickup 和一个 delivery。
- pickup demand 大于零，delivery demand 为其相反数。
- 所有算法内部节点均使用 index，不混入 original ID。
- 每条真实列必须通过 `RouteChecker`。
- `servedRequests` 必须等于路线中同时出现 pickup 和 delivery 的请求集合。

### 11.2 RMP 不变量

- `columns.size == objectiveCoeffs.size == coefficients.size`。
- 每个 coefficient vector 长度等于当前 row 数。
- `solvedVersion <= modelVersion`。
- 只有相等时 primal/dual/objective 才 current。
- artificial columns 不消耗 fleet。
- 每类 row 有稳定 owner、sense、RHS 和 dual。

### 11.3 pricing 不变量

- forward label path 起于 start。
- backward label path 终于 end。
- open 和 completed 不相交。
- elementary exact mode 中请求不会重复。
- 标签 `currentNode` 与 path 端点一致。
- merge 后 start/end 各出现一次。
- merge 后所有请求 pickup-before-delivery。
- label RC、merge RC、direct route RC 在容差内一致。

### 11.4 cut 不变量

- cut coefficient 的 master 计算和 pricing 累积语义一致。
- cut dual 的符号与 row sense 一致。
- valid cut 不删除任何整数可行解。
- robust cost repair 不改变完整路线 reduced cost。

### 11.5 branch 不变量

- child row coefficient 对已有列和未来列一致。
- branch dual 进入 pricing。
- child 可行域符合分支定义。
- incomplete node 不用于 optimality proof。

### 11.6 日志最小要求

每次 CG iteration 输出：

```text
iteration
modelVersion / solvedVersion
RMP objective and status
positive artificial mass
active cuts by family
pricing mode
pricing termination
best reduced cost
routes found / inserted / duplicate
forward/backward labels and dominance counts
merge pairs
elapsed time
```

每个 B&B node 输出：

```text
node id / parent / depth
branch rows
LP status
valid lower bound or N/A
incumbent
prune reason
children
```

## 12. 明确禁止的错误实现

以下做法即使能让某些测试更快或目标值更好，也不能接受：

1. pricing 超时后返回空列表并当作“无负列”。
2. 用 `RMP objective <= heuristic UB` 证明其是 lower bound。
3. 只在返回路线时做 RC audit，却不验证最小负列是否遗漏。
4. 加列或加 cut 后不重求 RMP。
5. 为了通过测试把容差放大到足以吞掉真实负约化成本。
6. 直接删除保护上限，却不提供可中断和状态传播。
7. 在 exact mode 中启用未经证明的 NG 实现。
8. 使用错误的 superset dominance 仅因为当前算例恰好成功。
9. 新增一套独立“正确 solver”，留下旧入口继续输出错误状态。
10. 通过 hard-code `AA30_12` 最优路线或目标值通过验证。
11. 用 MILP 结果替换列生成结果后声称论文算法已复现。
12. `ARC_FORCE` 在 master 表示“至少一条路线经过”，pricing 却过滤所有其他路线。
13. 忽略 branch row dual，只靠过滤现有路线。
14. 找到任何 incumbent 就设置 `optimal=true`。
15. 把历史实验结果写成本次实时结果。
16. 比较不同实例、不同请求截断或不同目标函数，却称为同算例对照。
17. 为性能删除 `RouteChecker` 或 reduced-cost direct audit。
18. 随意增加顶层目录、复制现有类或大规模改包名。

## 13. 建议的实际修改顺序

其他 Agent 接手时，按以下提交粒度推进，每次只解决一个可验收问题：

1. `status: propagate pricing termination and CG status`
2. `fix: invalidate stale master solutions after model changes`
3. `fix: report actual column insertion and re-solve after cuts`
4. `fix: implement paper subset dominance with tiny counterexamples`
5. `test: add exhaustive tiny pricing oracle in Verify`
6. `feat: add forward-only and backward-only exact pricing modes`
7. `feat: add static half-way bounded bidirectional labeling`
8. `feat: add dynamic half-way with explicit provenance`
9. `fix: restrict paper SR mode to triples and validate merge parity`
10. `feat: add robust row abstraction inside existing cut/master files`
11. `feat: implement rounded-capacity and 2-path separation`
12. `feat: repair DTI/PTI after robust arc duals`
13. `feat: replace exact-path arc branching with set-outflow branching`
14. `fix: include every branch dual in pricing`
15. `fix: make BCP optimal status depend on complete tree proof`
16. `perf: persistent CPLEX RMP and dominance/merge indexing`
17. `exp: implement six paper pricing strategies and statistics`

每次提交前至少执行：

```powershell
& .\build.bat
& .\verify.bat PDPTW_instances\RC\AA30_12.ll
```

涉及 pricing correctness 时还必须执行 tiny oracle；涉及最终 objective 时运行 MILP 对照。

## 14. Agent 交接检查表

新 Agent 开始工作前：

- [ ] 完整阅读本文档。
- [ ] 阅读对应要修改的现有 Java 文件，不凭类名猜实现。
- [ ] 运行 `git status --short`，保留用户已有未跟踪文件。
- [ ] 确认不读取或依赖 `reference/`、`Pattern`。
- [ ] 运行当前基线并记录环境。
- [ ] 明确本轮只处理哪个 Phase 和哪个验收门槛。

修改中：

- [ ] 不建立平行框架。
- [ ] 每个截断状态向上传播。
- [ ] 新增 row 时同步 master coefficient、dual 和 pricing contribution。
- [ ] 新增资源时同步 forward、backward、dominance、merge 和 direct audit。
- [ ] 保持 MILP oracle 独立。
- [ ] 不删除用户文件或清理工作区。

提交结论前：

- [ ] 说明执行了哪些命令。
- [ ] 区分实时结果与历史结果。
- [ ] 区分 feasible、limited、LP optimal 和 integer optimal。
- [ ] 检查 model/solved version。
- [ ] 检查人工列质量而非只数列数。
- [ ] 检查 direct reduced-cost audit。
- [ ] 检查路线独立可行性。
- [ ] 更新本文档中已经变化的状态和命令。

## 15. 结合 Codenote 可参考的优化空间

在用户允许读取的当前项目范围内，没有发现名为 `Codenote`、`CodeNote` 或
`code-note` 的独立文件。依照用户明确要求，本次没有读取 `Pattern` 或 `reference`，
因此本节不能引用这些目录中的具体条目。这里把“Codenote”理解为当前项目已有代码注释、
`README`、`milp/model.md` 及老师提出的“沿当前结构继续实现”这一开发约束所体现的
工程方向。若老师另有独立 Codenote 原文，应在获得内容后逐条补充映射，不能猜测引用。

### 15.1 正确性契约优先于算法堆叠

当前项目已经同时出现 CG、cuts、NG、branching、heuristic 和 MILP，但状态合同没有同步
成长。最优先的优化不是再增加算法名称，而是让每层回答：

```text
输入是什么？
输出是什么？
是否完整？
为何停止？
当前数值能否作为 bound？
由什么独立证据验证？
```

这应通过现有 result 类的嵌套状态完成，不需要新建框架。

### 15.2 收紧依赖方向

目标依赖方向应保持：

```text
data
  -> labeling / cuts / branching value rules
  -> colgen
  -> solver
  -> Main / Verify

milp remains independent
```

当前 `colgen`、`cuts`、`branching`、`labeling` 之间存在相互引用。优化时不必立即大拆包，
但新增逻辑应避免继续加循环依赖：

- cut/branch row coefficient 通过现有 value object 或嵌套接口传递。
- pricing 不直接依赖 B&B 节点对象，只接收不可变 row/dual 视图。
- `PDPTWSolver` 只编排，不实现 pricing 细节。

### 15.3 用显式状态替代布尔值

当前 `improved`、`optimal`、`feasible` 等布尔值承载过多含义。建议改为枚举状态，并
保留原布尔 getter 仅作为兼容派生值。例如：

```text
isOptimal() = status == OPTIMAL
hasIncumbent() = incumbent != null
hasValidLowerBound() = nodeRelaxationStatus == LP_OPTIMAL
```

这样可减少“找到了可行解就 optimal”的错误。

### 15.4 先建立 oracle，再优化热点

可参考的优化闭环：

```text
tiny exhaustive oracle
  -> correctness baseline
  -> profiler identifies hotspot
  -> one optimization
  -> oracle equivalence check
  -> benchmark
```

不应先根据直觉重写标签算法。当前最有价值的 oracle 已经存在一半：

- `RouteChecker` 提供路线可行性。
- direct reduced-cost audit 提供路线 RC。
- `ArcMilpSolver` 提供 small-instance integer optimum。

tiny 全路线枚举和 fixed-dual pricing oracle 已补在 `Verify.java`。后续优化必须持续以
该 oracle 作为 pricing correctness 提交门禁。

### 15.5 标签对象的内存优化

当前每次 getter 多次 clone `BitSet`，每次扩展复制完整 path list。完成正确性后，可在
现有 `Label.java` 中优化：

- 标签内部保持 immutable。
- path 改为 `predecessor + currentNode`，只在形成路线时展开。
- 为 `completed/open/SR state` 缓存 hash。
- dominance bucket 使用稳定 key，避免反复 clone 后作为 map key。
- 被支配标签设置 inactive 标志，queue poll 时跳过。

这些改动能减少内存与 GC，但必须保持标签状态不可被外部修改。

### 15.6 merge 索引优化

当前按 node 和 backward open mask 建索引已经比全笛卡尔积更好。进一步可在现有
`BidirectionalLabelingSolver` 中：

- open mask 后再按 load 分桶。
- 对 time 排序，用范围查询排除 `f.time > b.time`。
- completed mask 使用快速 disjoint test。
- 先计算便宜的 compatibility，再计算 cut merge correction。
- 对已找到的路线使用节点序列 hash 去重。

任何索引都必须证明不会遗漏 compatible pair，不能以 heuristic filter 代替 exact merge。

### 15.7 RMP 增量化

当前每轮将完整 dense matrix 交给新 CPLEX 模型。性能阶段可以在现有
`CplexLPSolver.java` / `MasterProblem.java` 内改为持久会话：

- 初次创建请求行和 fleet row。
- 新列使用 CPLEX column API 增量加入。
- 新 cut/branch row 增量加入。
- 保存和复用 basis。
- 只在结构变化时同步系数。
- 明确关闭 native resources。

fallback `LPSolver` 保持独立重建路径，用于测试和无 CPLEX 环境。

robust row 加入后，逐路线扫描弧计算 row coefficient 会成为额外热点。可以在
`Column`/`MasterProblem` 的现有生命周期内按 row id 缓存系数；缓存必须随 column 与 row
结构版本一起失效，不能复用 stale coefficient。

### 15.8 两级 pricing

论文实验使用 heuristic pricer 加速，但 exact 结论必须由 exact pricer收尾。可在同一个
`BidirectionalLabelingSolver` 中提供模式参数：

```text
heuristic pricing:
  tighter label/route budget
  optional heuristic dominance
  找到负列即可返回

exact pricing:
  proven dominance only
  no hidden truncation
  complete/no-negative certificate
```

CG 先调用 heuristic；若找不到负列，再调用 exact。不能因为 heuristic 返回空就停止。

### 15.9 配置可重复性

所有会改变算法行为的参数应集中到 `SolverConfig`，并在运行开始完整打印：

- pricing strategy。
- dominance mode。
- half-way mode。
- exact/heuristic mode。
- cut families 和 limits。
- branch scheme。
- label/merge/route limits。
- CPLEX threads 和 tolerances。
- random seed。

不要让相同命令因为未打印的 JVM property 而产生无法解释的不同结果。

rounded-capacity/2-path separation 的 constructive heuristic 必须使用固定 seed、固定重复
次数和显式 violation threshold，并把这些参数打印到运行日志；现有论文原文没有给出足以
唯一恢复这些工程参数的数值，不能把自行选择的默认值称为论文精确参数。

### 15.10 统计和性能分析

当前只能看到 CG iterations、columns 和 cuts。论文复现需要更细统计。建议扩展现有
result classes，不新建日志框架：

```text
labels created / processed / dominated by direction
dominance comparisons
queue peak
merge candidates / compatible / accepted
pricing calls by heuristic/exact
RMP solve time
cut separation time by family
branch node time
half-way movement
duplicate columns
```

先输出结构化单行文本或 CSV 行到现有 stdout/solution report；若确需长期批量实验文件，
先与老师确认位置，再新增单一、明确用途的结果文件，不创建随意的日志目录树。

dynamic queue 当前为保持 active-count 精确会执行 `removeIf` 清理，单次可能扫描整个 queue。
后续可用 inactive tombstone、分方向 active counter 和惰性 poll 清理替代，但必须保持
boundary label 的更新语义以及 tie 选择完全不变。

### 15.11 安全预处理

`PDPTWInstance` 已计算基础 `feasibleArc`，但 pricing 未充分使用。可优先启用确定安全的：

- time-window 不可行弧删除。
- 进入 start、离开 end 的弧删除。
- start 到 delivery、pickup 到 end 的不合法弧删除。
- 同请求 delivery 到 pickup 删除。

更激进的 arc elimination 必须证明在当前 elementary/relaxed pricing 语义下安全。论文结论
特别提醒 non-elementary PDP pricing 中的预处理可能导致异常，因此 experimental NG 模式
不能直接复用 elementary exact 的所有支配和删弧结论。

### 15.12 文档作为实现门禁

后续每完成一个 Phase，应更新：

- 差距矩阵的状态。
- 对应命令。
- 新状态枚举的语义。
- 新增不变量和测试。
- 实测环境和结果。

不要只改代码不改本文档。本文档应始终能让一个没有对话上下文的新 Agent 判断：

1. 当前哪些结果已被证明。
2. 哪些只是 heuristic 或 limited。
3. 下一处应该改哪个现有文件。
4. 修改后必须跑什么测试。
5. 什么条件满足后才能进入下一阶段。

## 16. 历史阶段优先项（已由第 18.12 节取代）

Phase 0、Phase 1、Phase 2、Phase 3、Phase 4A，以及 Phase 4B 的 robust row、DTI/PTI、
rounded-capacity、2-path、paper-compatible branching 和代表性 cut-aware child tree 已完成。
当时优先任务转为关闭仍会影响论文结论的广度和统计缺口：

```text
P0/P1: 默认 cut cap 下更深、多 cut 或更大 fractional tree 的 exact-node certificate
P1: 固定论文 instance/strategy/config matrix，批量生成 workload 表
P1: 为新增 row family 同时提供 validity 与 pricing-dual capability 证据
持续保持：未知 row 默认 fail closed，robust cuts 先于 SR cuts
```

以下 n=14 结果是 robust separation 阶段保留的历史回归（`PDPTW_instances/RC/t_AA40_14.ll`，命令
`run.bat ... --robust --nong --pricing=dynamic`）：6 次 CG，1167 列，1168 行模型，
RMP=498.4906，SR cuts=60，robust Phase-I mass=0，artificial mass=0，3 辆车的可行启发式解，
耗时约 2.10 s（无 robust 对照约 1.18 s）。该实例在 2-path 接入后的回归中没有触发新增
rounded-capacity 或 2-path row；这不代表 separation 对所有实例都为空。当前结果是
`PRICING_COMPLETE` 的 LP/启发式状态，不是完整 BCP 最优性证明。

rounded-capacity 工程化规则固定为：从单客户节点和 pickup-delivery 对生成候选，按 fractional
outflow 最小节点扩展，按 violation 降序和节点字典序稳定排序，使用
`kappa(S)=max(1,ceil(q(pred(S)\\S)/Q),ceil(-q(succ(S)\\S)/Q))`，并限制 active robust rows 为 60。
这些候选扩展和上限是可重复实现参数，不应表述为论文唯一规定的随机参数。

`paper_required/` 已包含 Ropke 2009、Kohl 1999、Jepsen 2008、Righini-Salani 2006 等本阶段
所需原文。后续来源边界必须保持：Ropke 2009 支持 robust row、RCI/2-path、forward DTI
和 branching 描述，但 backward PTI 与双向 merge repair 应依据目标 Gschwind 2018，不能
错误归因。默认 `AA30_12` 带 cuts/NG 仍没有 proven LP bound。

## 17. 深度复现交接手册（2026-07-23）

本节是后续 Agent 的唯一执行入口。目标不是重新解释 PDPTW，而是把论文算法合同、
当前 Java 类的责任边界、已经有的证据、下一处应修改的位置和不能声称的结果连成
一条可执行路径。老师要求在当前项目结构内继续实现，因此本节明确禁止新建平行
solver、平行 master 或第二套测试框架。

### 17.1 当前范围与硬约束

当前本地目标论文是 Gschwind, Irnich, Rothenbächer and Tilk (2018)：

    G:\optbp\PDPTW20260528\PDPTW20260528\Bidirectional labeling in column-generation algorithms for pickup-and-delivery problems.pdf

允许使用的辅助原文已经放入 paper_required：

| 来源 | 只用于什么 |
|---|---|
| Gschwind et al. (2018) | 双向 labeling、DTI/PTI、dynamic half-way、SR、robust row、论文 branching 和实验口径 |
| Ropke and Cordeau (2009) | RCI/2-path 定义、分离 heuristic、DTI 变换和 set-outflow/vehicle branching |
| Kohl et al. (1999) | 2-path 的 TSPTW/有序可行性思想 |
| Jepsen et al. (2008) | SR 公式、l=2、三请求枚举和 tailored dominance 背景 |
| Righini and Salani (2006) | bidirectional half-way 和兼容 merge 背景 |

不要读取、不要修改、不要加入提交：

    Pattern/
    reference/
    paper_required/
    milp/
    lib/
    .agent/
    论文 PDF 文件

这些目录可以存在于工作区，但不属于当前 Java 项目的 Git 交付内容。不要使用批量
删除命令；不要使用 git add .；每次只暂存明确的 tracked 文件。

当前分支和基线提交：

    branch: codex/pdptw-paper-reproduction
    baseline: ed45919 feat: add deterministic two-path separation

本节末尾的优化空间只讨论正确性闭环之后的性能工作，不能用优化替代论文合同或
测试证据。

### 17.2 论文合同与源码映射

项目真实数据流：

~~~mermaid
flowchart TD
    A["Main CLI / SolverConfig"] --> B["PDPTWSolver"]
    B --> C["ColumnGenerationSolver"]
    B --> D["BranchAndPrice"]
    C --> E["MasterProblem / RMP"]
    C --> F["CutManager"]
    C --> G["BidirectionalLabelingSolver"]
    F --> E
    E -->|request, fleet, robust, SR duals| G
    G --> H["ResourceExtensionFunction"]
    H --> I["forward/backward labels"]
    I --> J["merge and complete routes"]
    J --> C
    D --> C
    D --> E
    K["Verify.java"] --> F
    K --> G
    K --> E
~~~

#### A. 输入和节点编号

PDPTWInstance 将节点固定为：

    0, pickup(0), delivery(0), pickup(1), delivery(1), ..., endDepot

不能假设 benchmark 文件中的原始客户编号等于内部数组下标。后续实现必须调用
getPickupIndex(requestId)、getDeliveryIndex(requestId)、getRequestId(node)。
Node.getLoad() 在 pickup 上为正、delivery 上为负；容量资源始终检查
0 <= load <= Q。PDPTWInstance.isFeasibleArc 只提供基础弧过滤，真正的当前时间、
等待、due time 和 route duration 仍需在资源扩展中检查。

#### B. Master / Column Generation

MasterProblem 的行顺序必须保持：

    request partitioning rows
    fleet row
    robust arc rows
    SR rows
    branch rows

增加任意新行后，必须同步人工列和真实列系数、row offsets、解后 dual 数组、
ColumnGenerationSolver 的 pricing 输入、ResourceExtensionFunction 的 route audit、
以及 artificial/Phase-I 统计和最优性门控。

每轮列生成的顺序是：

    solve current RMP
    if no positive robust Phase-I mass:
        RCI separation
        2-path separation
        add pending robust rows
        SR separation
        add allowed branch rows
    solve pricing with current duals
    audit and insert negative columns
    repeat until pricing is exhaustive and no negative route remains

当前代码已经把 RCI -> 2-path -> SR 接入同一循环。任何后续 cut family 不得绕过这个
顺序，也不得在 RMP 仍有正 Phase-I mass 时把状态标成 exact。

#### C. 约化成本和 DTI/PTI

基础完整路线 reduced cost：

    c(route) - fleetDual - sum(requestDual[r] for served r)

robust row 的每条有向弧系数必须沿完整 node sequence 逐弧累加，不能按 served request
集合近似。GE/LE row 的 signed dual 进入 pricing arc cost；完整路线的 direct RC 必须
与 label/merge 结果相等。

robust dual 会破坏原始 reduced-cost matrix 的 DTI 或 PTI。当前实现的合同是：

    forward: repair DTI
    backward: repair PTI
    merge: repair delta must cancel on every complete route

Ropke 2009 的 theta 是每个 request 对所有 i,k 的最大违反量；目标论文把这个思想用于
robust cuts 后的双向强 dominance。后续改变 row 或 dual 符号时，必须重新运行
ResourceExtensionFunction 的 forward DTI、backward PTI 和 Verify 的 complete-route
repair invariance。

#### D. SR cuts

论文只使用：

    SR(U, l): sum_r floor(a_r(U) / l) * lambda_r <= floor(|U| / l)
    l = 2
    |U| = 3

当前 separation 是三请求组合枚举、violation 降序、字典序稳定 tie-break、active cap=60。
forward 在 pickup visit parity 上累计，backward 在 delivery visit parity 上累计，merge 要修正
前后标签对同一请求的 double count。SR 是 non-robust cut，必须通过 parity resource，
不能只作为一条简单 arc row。
#### E. Rounded-capacity RCI

对 S subset of pickup/delivery nodes：

    x(delta+(S)) >= kappa(S)
    kappa(S) = max(1,
        ceil(q(pred(S) \ S) / Q),
        ceil(-q(succ(S) \ S) / Q))

当前 CutManager 的候选扩展：从每个 customer node，以及每个 pickup-delivery pair 开始；
每次选择加入后 fractional outflow 最小的节点；收集 rhs-flow 超过阈值的候选；按
violation 降序与 bitset key 字典序稳定排序；只保留 active robust row cap 内的行。
行系数是 feasible directed arcs 从 S 离开的数量。

这是 deterministic engineering variant。Ropke 2009 的原始 heuristic 用 f(S) 和随机
alpha 参数多次调用；当前实现没有声称恢复这些未唯一公开的工程参数。若未来做论文
口径实验，必须增加显式 SolverConfig 参数、固定 seed、调用次数、权重和日志字段，
不能暗中改变当前 deterministic 版本。

#### F. 2-path cuts

论文不接受“只检查 S 内部是否存在一条 TSP route”作为充分检查。有效条件是：

    x(delta+(S)) >= 2

当且仅当不存在一条满足容量、time window、pairing/precedence 的单车路径，且该路径
按三个阶段访问：

    pred(S) \ S -> S -> succ(S) \ S

当前 CutManager 的实现合同：

1. 从每个 customer node 作为 seed；
2. 逐步加入使 x(delta+(S)) 最小的未加入节点；
3. 当 flow > 3 时停止该 seed；
4. 对 flow < 2 的集合调用 exact ordered label-setting；
5. 前一阶段全部访问完才进入下一阶段；
6. delivery 只有在对应 pickup 已访问后才可扩展；
7. 每个状态检查基础弧、等待、due time、capacity 和 route duration；
8. 对相同 (lastNode, visitedRequiredNodes) 保留最早时间；
9. 状态超过 500000 时返回 limited，不加入 cut；
10. 有效行是 family=2PATH、sense=GE、rhs=2、有向 delta+(S) 系数；
11. 重复行由 RobustRow 的数学等价判断消除。

Ropke 2009 §6.2.2 使用的不是 `U[0,0.1]`，而是对选择节点时涉及的每个 `x_ij` 加 `[0,0.3]`
范围内的随机数，并且每个 customer start 要重复运行多次；checked set 的 feasibility 结果
放入 hash table，避免重复 exact test。`71f9c32` 已在 paper profile 中实现每个 start 5 次、
逐 trial/逐真实路线弧 iid uniform 扰动，并把 seed、trial 数、noiseMax、state cap 和采样口径
写入 `SOLVER_CONFIG`。真实 violation 和严格 `<2`/`>3` 边界始终使用未扰动 flow；complete
与 incomplete feasibility 都按 set 缓存。engineering/Verify profile 保留 noise=0、单 trial，
所以旧工程基线不被随机化默认值改变。

### 17.3 已实现、已验证、只能有限声称

| 模块 | 当前状态 | 证据 | 不能声称 |
|---|---|---|---|
| 基础 RMP/CG | 严格词典序 Phase-I/II、显式 status/modelVersion/三类 artificial 门控 | build、tiny CG/Phase-I certificate | 所有大实例都 exact |
| 七种 pricing | FULL、STATIC-SS/SW、DYNAMIC-SS/SW、FORWARD、BACKWARD | 60 dual x 7 strategies = 420 runs, 0 failures | 论文完整 workload 统计 |
| dynamic final merge | 最终 `H=(H_F+H_B)/2` 用于论文 forward-candidate test | 单调边界证明 + 3-route 专项 oracle；唯一负 RC 路线只能在 `H=15` 后的 delivery 合并 | 任意规模的性能统计 |
| DTI/PTI | forward/backward repair 和 merge correction | tiny direct RC audit | 新 row family 仍需逐类 pricing-dual 审计 |
| SR | l=2、三请求、cap=60、parity/merge、tailored dominance；NG 回退 conservative | 双模式 overlapping-SR oracle + direct label contract | 论文完整 workload 统计 |
| robust row | directed coefficient、GE/LE、Phase-I、dual propagation；validity 与 pricing-dual 双 gate | robust row contract + Phase-I/II fail-closed 反例 + 等价行保守合并 | 未审计 row 的 validity 证明 |
| RCI | deterministic candidate heuristic | RCI kappa/delta+ contract | 论文随机 separation 参数 |
| 2-path | deterministic seed expansion + ordered feasibility | 2-path time-window contract | 大规模 separation 完整实验 |
| n=12 | AA30_12 no-cuts 与 60 SR cuts/no-NG 均在 root 得到 421.699417814 | 实时 B&P 输出 | NG 的 proven bound |
| n=14 | t_AA40_14 dynamic, robust/no-robust 在 2-path 接入后均为 498.4906 | run output and route audit | 完整 BCP integer optimum |
| n=16 | AA40_16 dynamic + 60 SR cuts/no-NG 在 root 得到 548.476572043 | 实时 B&P + PAPER_STATS | 非整数大树证书 |
| branching | vehicle-count + deterministic SET_OUTFLOW rows；branch dual 已进入 pricing 并有合同测试 | `Verify` branching row/CG contract、tiny root-fractional tree | 论文全部候选启发式和大实例树统计 |
| BCP tree | `TreeStatus`、open/prune/certificate counters；只有 exhaustive lexicographic Phase-I 可判 infeasible | root-integral n=12/n=14/n=16 + no-cuts/cut-aware `--tiny-bp` closed trees | 默认 cut 配置下更大非整数树和完整实验统计 |
| cut-aware active rows | fixed-dual oracle + full-master/CG objective、row order、dual sign、model version + child-row snapshot 对照 | 7 strategies master；5-request preloaded-row child tree；8-request default-cap K3+C5 真实 separation/child inheritance | 默认 cap 下更深、多 cut 或更大 active-cut tree |
| experiments | 1-2 instances and tiny contracts | current run logs | paper Tables 1-3 reproduction |

该阶段按功能覆盖估计，核心程序约 95%-97% 已有可运行实现；按严格的完整论文
Branch-Cut-and-Price 复现估计约 88%-91%。这个数字不应替代逐项验收表，尤其不能
把一个 n=14 可行解当作整数最优证明。

### 17.4 历史差距账本（当前状态以第 18.12 节为准）

#### 1. 论文 branching

Gschwind 2018 §2.4 和 Ropke 2009 §6.3 的 exact branching 不是单弧 forbid/force。当前
实现已完成这两类 branch row 的最小数学闭环，顺序是：

1. 先对车辆数 z = x(delta+(0)) 做 floor/ceil 分支；
2. 如果车辆数已经整数，再用 greedy 找 fractional vertex subset S；
3. 生成 x(delta+(S)) <= floor(value) 与 x(delta+(S)) >= ceil(value)；
4. 两条 row 都进入 MasterProblem 的 branch-row 区域；
5. branch dual 沿同一 RobustRow/DTI/PTI 管线进入 pricing；
6. 证明两个 child 覆盖父节点整数可行解且不重叠。

当前 `ARC_FORBID`、`ARC_FORCE`、`PRECEDENCE` 值仅保留兼容旧实验；论文兼容选择器不再
选择它们。`SET_OUTFLOW` 已在已有 `BranchingRule`、`MasterProblem`、`BranchAndPrice`
中实现，先完成 vehicle-count，再按 fractional outflow 选择集合并生成两个 floor/ceil child。
no-cuts、active-row 和一个 `SET_OUTFLOW -> vehicle-count` 两层 tiny tree 已验证代表性 exact
BCP 生命周期；default-cap K3+C5 证书还验证了真实 SR separation 与 child 继承。仍未完成
的是默认 cut 配置下更深、多 cut 或更大实例的非整数树，以及新 row family 的 validity
证明，而不是 branch row 本身的弧系数接线。

#### 2. 节点级 exact CG 和 BCP 状态

必须区分：

    RMP_INFEASIBLE
    PRICING_LIMITED
    PRICING_COMPLETE
    LP_OPTIMAL
    INCUMBENT_HEURISTIC
    BCP_OPTIMAL

只有节点 pricing exhaustive、模型版本已求解、人工变量为零、所有 active rows 都已
计入、branch dual 已生效时，节点 lower bound 才能用于 prune。全树只有 open node 为空、
incumbent 已独立 RouteChecker 复核、所有被剪枝节点都有合法 bound 时才可报告 BCP_OPTIMAL。

`BranchAndPriceResult` 已在现有类中增加以下结构化字段，不新建日志框架：

    openNodes
    prunedByBound
    prunedByInfeasibility
    globalLowerBound
    treeStatus
    terminationReason

仍待增加的是按节点记录 `exact/limited` 计数和 cut family 统计；当前结果对象已经能区分
`OPTIMAL`、`PRICING_LIMITED`、`TIME_LIMIT`、`NODE_LIMIT`、`INCUMBENT_HEURISTIC`、
`INFEASIBLE` 和 `NO_INCUMBENT`。只有 `TreeStatus.OPTIMAL` 才允许上层把结果当作完整
树关闭；根节点整数但带有未经证明的下界时，会保留 heuristic 状态。

#### 3. dynamic half-way 语义审计

该项已完成，不需要保存历史 boundary label 身份，也不需要修改 merge 集合。动态循环中
`H_F` 单调不增、`H_B` 单调不减：任一被停止的 forward label 满足
`t_f > H_F(at stop) >= H_F(final) >= H`；任一被停止的 backward label 满足
`t_b <= H_B(at stop) <= H_B(final) <= H`。因此最终取任意
`H in [H_B(final), H_F(final)]`，包括当前中点，都不会把历史 forward boundary label 从
论文 pp.524 的 `end depot or t_f > H` candidate test 中删掉；所有 backward labels 仍按论文
要求参与同顶点兼容检查。被 dominance 淘汰的标签由论文 Proposition 2 的替代路径论证覆盖，
无需保留失活快照。

`Verify.checkDynamicHalfwayFinalMergeCertificate()` 进一步构造 3 条可行路线，其中唯一负
约化成本路线为 `[0,1,2,3,4,5]`、`rc=-0.1`，最后 delivery 时间 16 且最终 `H=15`，forward
不能把该标签扩展到终点，只能依赖非仓库 merge。DYNAMIC-SS/SW 均穷尽返回该唯一路线，
并观察到双侧 boundary labels、方向切换和实际 merge pairs。生产算法保持不变，仅补充上述
不变量注释和回归证书。

#### 4. SR tailored dominance

该项已由 `ede25ad feat: add tailored subset-row dominance` 闭合。elementary pricing 默认
启用 Jepsen Proposition 6：令 `eta_q(L)=srVisits_q(L) mod l_q`，对
`Q={q | sigma_q<0 and eta_q(L1)>eta_q(L2)}`，只有
`rc(L1)-sum_{q in Q} sigma_q <= rc(L2)` 才允许 `L1` 支配 `L2`。完整 visit count 不压缩成
parity，因为 merge correction 仍需复原完整路线 coefficient。NG/non-elementary 没有同一
common-extension 证明，生产 solver 会自动回退 conservative equality。

现有 direct contract 覆盖单 cut、多 cut、同 residue 不同 raw count、零 dual、错误正 dual、
forward/backward、strong/weak open 关系和 NG 回退；overlapping-SR oracle 覆盖 3 dual cases
× 7 strategies × 2 SR modes。tailored 没有返回 conservative/oracle 外路线，精确最小 RC
完全一致，FULL 保持完整 negative route set；实际删除 17 条被支配负路线，dominance 计数
从 102 增至 213。CPLEX 与 fallback 均为 0 failures。

#### 5. NG 与论文边界

目标论文 pp.529 将 ng/state-space relaxation 作为未来方向，不是论文六策略的已实现
组件。因此：

    --nong + elementary exact = 论文核心 correctness 口径
    default NG = 项目扩展/性能模式

任何 NG 运行都不能生成 LP_OPTIMAL 论文 exact 证明；README 和日志必须把 NG 标为扩展。

#### 6. 论文实验统计

论文比较的是同一个 dual/run 上的六种策略，而不是各自独立随机起点。至少应在既有
result classes 中增加结构化字段：

    labelsCreated / labelsProcessed / labelsDominated
    dominanceComparisons
    forwardQueuePeak / backwardQueuePeak
    mergeCandidates / mergeCompatible / mergeAccepted
    pricingTimeByStrategy
    RMP solve time
    RCI rows / 2-path rows / SR rows
    branch nodes / exact nodes / limited nodes

只做 1-2 个实例验证即可满足当前复现节奏，不需要马上跑论文全量 40/30 个实例。
### 17.5 继续复现的固定操作顺序

所有命令在项目目录执行，并且只使用 PowerShell：

~~~powershell
Set-Location G:\optbp\PDPTW20260528\PDPTW20260528
& .\build.bat
& .\verify.bat --tiny-oracle
& .\run.bat .\PDPTW_instances\RC\AA30_12.ll --nong --pricing=dynamic
& .\run.bat .\PDPTW_instances\RC\t_AA40_14.ll --robust --nong --pricing=dynamic
~~~

检查结果时必须记录：

    CG Status
    termination detail
    modelVersion / solvedVersion
    positive artificial mass
    positive robust Phase-I mass
    pricing exhaustive flag
    columns and cuts by family
    current RMP objective
    proven lower bound (if and only if gated)
    feasible incumbent and route audit
    elapsed time

建议每个功能使用一个小提交，提交前：

~~~powershell
git diff --check
git status --short
git diff --stat
git add README.md src/main/java/pdp/Verify.java
git commit -m "test: add ..."
~~~

实际暂存文件必须根据本次修改调整；禁止 git add .。如果工作区出现论文、
reference 或其他 untracked 目录，只保留在工作区，不要清理或提交。

### 17.6 现有源码职责速查

| 文件 | 继续修改时负责什么 | 不要把什么塞进来 |
|---|---|---|
| Main.java | CLI 解析、solver 配置透传 | 算法状态和 cut 数学 |
| SolverConfig.java | 默认参数和论文/扩展开关 | 临时实验分支 |
| PDPTWSolver.java | LP/B&P 总入口、状态展示、heuristic incumbent | 第二套 CG |
| ColumnGenerationSolver.java | RMP -> separation -> pricing 循环和 CGResult | 具体 label dominance |
| MasterProblem.java | 行、列、dual、Phase-I、branch offsets | candidate separation heuristic |
| CutManager.java | SR、robust row、RCI、2-path separation | CPLEX 细节和 route solver |
| ResourceExtensionFunction.java | arc cost、dual、DTI/PTI、SR/robust transition | master row 生命周期 |
| BidirectionalLabelingSolver.java | forward/backward labels、half-way、merge、pricing status | 直接创建 master rows |
| BranchingRule.java | branch decision 数据和 route feasibility | 求解整个节点树 |
| BranchAndPrice.java | open nodes、child、bound、incumbent、tree status | 重新实现 labeling |
| Verify.java | tiny contracts、fixed-dual oracle、直接 RC/route audit | 生产求解路径 |
| Diag.java | 只读诊断和性能观察 | 默认算法行为 |

### 17.7 交接前检查清单

下一位 Agent 开始前必须：

- 读本节 17.1-17.6；
- 检查 git log，确认没有把 untracked 论文目录误加入；
- 跑 build 和 tiny oracle；
- 阅读将要修改类的现有实现，而不是先创建新类；
- 给每个新 row 写出 sense、rhs、coefficient、dual sign、pricing arc effect；
- 给每个 heuristic 写出固定参数和 limited 时的保守处理；
- 至少添加一个可失败的 tiny contract；
- 用一个 n=12 或 n=14 实例验证行为；
- 只提交明确文件；
- 在 README 的差距矩阵和本节状态中同步更新。

### 17.8 当前 branching 实现合同（2026-07-23）

这一小节是下一位 Agent 继续实现时必须先读的 branch-row 合同。它只描述当前已有
代码和证据，不把尚未完成的树级 BCP 说成已经完成。

#### 17.8.1 论文来源边界

目标论文的 branching 小节是 §2.4（印刷页 526）。它明确给出层次：先对车辆数分支，
车辆数整数后再对顶点集合出流分支，并且两者都以

    x(delta+(S)) <= rhs  或  x(delta+(S)) >= rhs

的 master inequality 实现。`floor/ceil` 的完整子节点合同和“选择最远离整数的
fractional outflow 集合”可与 Ropke and Cordeau (2009) §6.3 对照。这里的 `b^r_ij`
是路线 r 穿越弧 `(i,j)` 的次数，因此 route coefficient 必须逐弧累加，不能用“是否
出现过该弧”的布尔值替代。

#### 17.8.2 现有类的责任边界

| 类 | 当前 branch 责任 |
|---|---|
| `BranchingRule` | `VEHICLE_COUNT`、`SET_OUTFLOW` 的不可变数据、side、floor/ceil RHS、弧/路线系数；旧 ARC/PRECEDENCE 只兼容读取 |
| `BranchAndPrice` | 先计算 `sum fleetCoefficient * theta`；若整数，按 deterministic minimum-outflow growth 搜索 fractional `S`，创建两个 child |
| `MasterProblem` | branch rows 仍位于原有 rows 末端；按 route coefficient 建列，按 side 设置 LE/GE，并暴露 branch dual |
| `ColumnGenerationSolver` | 每次 RMP solve 后把 branch dual 和 branch rule 顺序传给 pricing；有 additive dual 的 branch rows 才允许 lower-bound gate |
| `ResourceExtensionFunction` | 对车辆行把 dual 放在 start-depot departure arc；对集合行把 dual 放在 `i in S, j not in S` 的每条弧；统一做 DTI/PTI repair |
| `BidirectionalLabelingSolver` | 转发 branch rules/duals，merge 后 direct RC audit 扣除 branch row contribution；SET_OUTFLOW 不作为单路线过滤条件 |
| `Verify` | 检查 floor/ceil、集合不可变性、`delta+(S)` route coefficient、Master 行数、branch dual 弧贡献和 DTI repair |

#### 17.8.3 数学和对偶合同

车辆数分支的列系数是：

    a^vehicle_r = 1  (real route), 0 (empty/artificial column)

集合出流分支的列系数是：

    a^S_r = sum_{(i,j): i in S, j not in S} b^r_ij

若 branch row dual 为 `eta_b`，pricing 的每条弧贡献是：

    reducedCostArc(i,j) += -eta_b * a^b_ij

其中 vehicle row 的 `a^b_ij` 通过真实路线的首条 start-depot departure arc 分摊为 1，
从而整条路线恰好只贡献一次。这个分摊不改变完整路线 reduced cost，只是为了让
双向 label 的弧扩展保持 additive。

branch dual 也可能破坏原始 DTI/PTI；因此 `ResourceExtensionFunction.rebuildArcCosts`
把 robust row 和 branch row 一起纳入 potential repair。完整路线必须满足：

    sum(repaired arc costs) - repairedRouteDelta = direct route reduced cost

`Verify` 的 branching contract 已覆盖这个不变量，并确认 forward DTI violation 为零。

#### 17.8.4 当前 deterministic 集合选择

当前选择器从每个 customer node 作为 seed，每次加入使 fractional outflow 最小的未加入
节点，收集非空且不包含全部 customer nodes 的候选；singleton customer set 也允许，
因为论文的顶点集合出流行没有 `|S|>=2` 限制。候选评分是：

    distance(f) = abs(f - round(f))

选 distance 最大者，之后按 BitSet 字符串稳定 tie-break。它是可重复工程化 heuristic，
不是论文未完全公开的随机参数的声称复现。单车服务性识别在论文中是 NP-complete；当前
实现目前只做 deterministic growth，尚未补完整的单车服务性判定；后续如要提升论文
fidelity，应在现有 `BranchAndPrice` 内补一个有限 label-setting/route-feasibility 检查，
而不是新建第二个 branching 框架。

#### 17.8.5 已有证据与边界

- `build.bat`：通过。
- `verify.bat --tiny-oracle`：`60 dual cases x 7 strategies = 420 pricing runs, 0 failure(s)`。
- branching row contract：floor/ceil、directed coefficient、Master 行布局、pricing dual、DTI repair 全部通过。
- branching CG contract：带 `SET_OUTFLOW` rule 的 elementary CG node 返回 `LP_OPTIMAL`，
  positive artificial mass 为 0，且 direct reduced-cost audit 无新增 mismatch。
- `AA30_12` 和 `t_AA40_14.ll` 的根节点 CG 结果已有记录。
- `AA30_12.ll --bp --nocuts --nong --pricing=dynamic`：root CG 6 iterations、609 columns、
  RMP `421.699417814`，root LP 已整数，报告 `BRANCH_AND_PRICE_OPTIMAL`，2 辆车。
- `t_AA40_14.ll --bp --nocuts --nong --pricing=dynamic`：root CG 7 iterations、715 columns、
  RMP `498.4906`，root LP 已整数，报告 `BRANCH_AND_PRICE_OPTIMAL`，3 辆车。
  这两个实例都没有创建 child，因此它们验证的是 root-integral B&P 收口，不是
  `SET_OUTFLOW` 子节点搜索；非根节点行为由下面的 Verify 内存树探针覆盖。
- `verify.bat --tiny-bp`：`tiny-fractional-pair-3` 的 root LP 为 fractional，先创建
  `Vehicles <= 1` / `Vehicles >= 2` 两个 child；只有穷尽 Phase-I 后仍有正 branch artificial
  mass 的 child 才被判为 infeasible，另一支直接得到整数 incumbent。最终 3 个节点全部关闭，
  `TreeStatus=OPTIMAL`、`open=0`、`prunedByBound=0`、`prunedByInfeasibility=1`，独立路线
  检查覆盖 3 个请求且目标复算为 `42.099751242`。这个结果是 no-cuts 基线。
- 同一 `--tiny-bp` 继续执行 `tiny-cut-aware-fractional-5`：5 个请求被时间窗分成 3-request
  与 2-request 两簇，independent oracle 恰好枚举 21 条完整路线。预加载
  `SR S={0,3,4}, l=2` 和 departure robust GE row `rhs=2.5`，关闭 separation 与 NG。
  完整路线 root objective=`50`、fleet=`2.5`、SR activity=`1`、robust activity=`2.5`；
  `Vehicles <= 2` child 的 Phase-I objective 和 branch artificial mass 均为 `0.5`，由
  `EXHAUSTIVE_PHASE_ONE` 证明 infeasible；`Vehicles >= 3` child objective=`60`、三类人工量
  为零。当前两个 LP backend 都实测 3 nodes、exact=2、limited=0、infeasible=1、open=0、
  objective/globalLB=`60`。测试允许其他正确 LP 基解继续分支，不把“三节点”写成算法前提。
- `CGResult` 在 master dispose 前快照 active SR/robust/branch rows、constraint count 和
  model/solved version；root/down/up 分别核对 8/9 constraints、行顺序、sense、RHS、弧系数
  和 branch 参数。`TrackingCutManager` 还验证每个真实 B&P 节点读取两次预加载行且三类
  separation 调用均为零，避免把“调用 getter”误当成“行已进入 master”的证据。
- `BranchAndPriceResult` 现在暴露 `TreeStatus`、`openNodes`、bound/infeasible prune、
  `globalLowerBound` 和 `terminationReason`；这些字段用于区分完整树关闭和受限停止，
  不改变现有 `PDPTWSolver` 的旧构造器兼容性。

当前 lower-bound gate 允许无 NG、活动 SR rows 完整进入 pricing、robust rows 同时具备
`VALID_INEQUALITY_CERTIFIED` 与 `DIRECTED_ARC_ADDITIVE`、且 branch rows 支持 additive pricing
dual 的节点升级为 `LP_OPTIMAL`。兼容构造器建立的未知 robust row 默认 validity 为
`NOT_CERTIFIED`；Phase-I/II 都会输出阻断它的 row id/family/capability，且等价行重复加入时
采用保守合并，结果不依赖插入顺序。n=12 with 60 SR cuts 已在根节点闭合；带预装
SR/robust rows 的 fractional child 和默认 cap 下真实 SR separation/child inheritance
均有代表性证书。可选的树级证据扩展是默认 cap 下更深、多 cut 或更大 active-cut tree，并验证更大实例
所有用于 prune 的节点都维持同一 exact gate。`openNodes`、`globalLowerBound`、
exact/limited counters、incumbent 路线/覆盖/容量/时间窗/branch row/objective audit 已成为固定回归项。

### 17.9 Codenote/优化空间（必须在 correctness 之后）

当前工作区没有发现独立命名为 Codenote 的 tracked 文件，因此这里把源码注释、
Diag.java、Verify.java 和论文实验口径中的优化线索集中记录。优化优先级如下：

1. RMP 持久化：保留现有 MasterProblem 模型，减少重复建模和 row offset 重算；但必须
   保持 modelVersion/solvedVersion 和 dual propagation 不变。
2. 有向 row coefficient cache：RobustRow 已按 arc map 保存系数，后续可给 Column 缓存
   route coefficient；缓存 key 必须包含完整 node sequence 和 row version。
3. 2-path state key：当前 BitSet/string key 用于 correctness；大实例可换成紧凑 long mask
   或不可变 BitSet key，但必须先对比 ordered feasibility 结果。
4. 候选集合筛选：RCI/2-path 可把不可能违反的 flow>=rhs 集合提前过滤，但不能用
   served-request set 替代 directed route arcs。
5. label queue：dynamic 当前的 inactive cleanup 会扫描 queue；可使用 tombstone、
   active counter 和惰性删除，前提是 boundary label 语义和 tie 结果完全不变。
6. merge 索引：按 current node、completed/open masks、time/load 窗口建立兼容索引，只能
   减少候选枚举，不能把必要的 feasible pair 当作 heuristic 丢弃。
7. 安全预处理：可以逐条证明 time-window、depot、同请求非法弧；NG/non-elementary
   模式必须单独证明，不能直接复用 elementary exact 的删弧。
8. tailored dominance：后续只做 profiling 和实现级优化；必须保持 exact minimum RC、
   FULL oracle route set、无额外路线和 NG conservative fallback，不能只比较标签数。
9. 结构化实验统计：复用现有 result classes 输出 CSV-like 单行，避免新建日志树；统计
   应按 strategy、node、cut family 和 termination status 分组。
10. 性能 profiling：使用 Diag.java 和既有输出定位热点，优化提交必须附带前后同实例、
    同 dual、同 route audit 的结果。

优化总原则是：先闭合论文数学合同，再优化内存、队列和 merge；任何“更快但可能少列、
少路径或少分支”的修改都只能标记为 heuristic，不能进入 exact 门控。

### 17.10 当前工作树的权威验收记录与下一轮执行卡（2026-07-23）

本节用于消除“代码已改但文档仍引用旧状态”的问题。它记录当前工作树应当能够重现的
事实、每个事实的证据命令，以及下一位 Agent 的最小修改路径。若命令输出与本节不一致，
先确认分支和工作树，再更新本节；不要用历史日志覆盖实时结果。

#### 17.10.1 当前文件和职责锁定

本轮允许修改的核心文件仍限于已有目录：

```text
src/main/java/pdp/solver/Solution.java
src/main/java/pdp/solver/PDPTWSolver.java
src/main/java/pdp/branching/BranchAndPrice.java
README.md
```

下一轮涉及 pricing 时，优先在下列现有文件内完成，不新增 parallel solver 或日志框架：

```text
src/main/java/pdp/colgen/ColumnGenerationSolver.java
src/main/java/pdp/colgen/MasterProblem.java
src/main/java/pdp/labeling/BidirectionalLabelingSolver.java
src/main/java/pdp/labeling/ResourceExtensionFunction.java
src/main/java/pdp/branching/BranchAndPrice.java
src/main/java/pdp/Verify.java
```

`Pattern`、`reference` 以及未跟踪论文和依赖目录不在本次复现范围；它们不得被读取、
修改、暂存或提交。禁止使用 `git add .`。AGENTS 约束还禁止未经用户审批的批量删除。

#### 17.10.2 已证实的可重复事实

以下是“已证实”而不是“代码看起来已经有”的判定：

| 事实 | 证据 | 当前可以声称什么 |
|---|---|---|
| 项目可编译 | `& .\\build.bat` 返回 `Build done.` | Java 源码和已有依赖在当前环境可编译 |
| 7 种 pricing tiny 等价 | `& .\\verify.bat --tiny-oracle` | 60 个 dual case、7 种策略、420 次运行、0 failure |
| dynamic final merge | 同一 tiny oracle 的 `dynamic final-merge certificate` | 3-route oracle；唯一负 RC 路线 `rc=-0.1`，最终 `H=15`、末 delivery=16，DYNAMIC-SS/SW 只能经非仓库 merge 找到 |
| fallback LP 后端 | `java -cp target\\classes pdp.Verify --tiny-oracle` 与 `--tiny-bp` | 不加载 CPLEX jar 时，同一 Phase-I/active-row/tree suite 均通过 |
| SR/robust/2-path 接线 | 同一 tiny oracle 的 contract 行 | 行系数、sense、dual sign、Phase-I、DTI/PTI、merge repair 的小规模不变量成立 |
| branching row 接线 | tiny oracle 的 `branching row contract` 与 `branching CG contract` | vehicle/SET_OUTFLOW 的 floor/ceil、逐弧出流系数和 additive branch dual 成立 |
| 严格 Phase-I/II | tiny oracle 的 `lexicographic Phase-I certificate` | exact/limited base、robust rescue/impossible/tolerance、branch rescue 均正确分类 |
| 活动行完整主问题对照 | tiny oracle 的 `active-row master certificate` | 15 条完整路线、7 种策略、2 SR + 2 robust + 2 branch rows 的 objective/order/dual/version 一致 |
| cut-aware fractional child tree | `verify.bat --tiny-bp` 的 `tiny-cut-aware-fractional-5` | 21-route oracle；active SR + robust root/down/up row snapshots；Phase-I 0.5 infeasible child；objective/globalLB 60；open=0 |
| SET_OUTFLOW multi-level tree | `verify.bat --tiny-bp` 的 `tiny-set-outflow-fractional-6` | 30-route oracle；root fleet=3/outflow=2.5；SET_OUTFLOW down infeasible/up objective 73.074813432；再分 Vehicles <=3/>=4；objective/globalLB 84.199502484；双 backend open=0 |
| n=12 root B&P | `run.bat ... AA30_12.ll --bp --nocuts --nong --pricing=dynamic` | root LP integer；当前无 cuts/NG 模式报告 bound-certified root optimum |
| n=14 root B&P | `run.bat ... t_AA40_14.ll --bp --nocuts --nong --pricing=dynamic` | root LP integer；验证较大一点的运行稳定性 |
| n=12 cut-aware root B&P | `run.bat ... AA30_12.ll --bp --nong --pricing=dynamic` | tailored 默认；60 SR cuts、635 columns、8 CG iterations、root `OPTIMAL`，value `421.699417814` |

上述证据**不能**推出：任意未认证 row family 或任意规模的非整数 child 都 exact、论文所有
实验表已经复现，或 NG 模式是目标论文的 exact 算法。一个 tiny cut-aware tree 是代表性
生命周期证书，不是所有实例的归纳证明；报告中必须把这些结论明确分开。

#### 17.10.3 最终解状态字段的语义

`BranchAndPriceResult` 现在提供：

```text
TreeStatus treeStatus
int openNodes
int prunedByBound
int prunedByInfeasibility
double globalLowerBound
String terminationReason
int cgIterations
int totalColumns
double currentRmpObjective
```

`PDPTWSolver.buildSolutionFromColumns` 将这些字段传入 `Solution` 的扩展构造器；旧的
LP-only 构造器保持兼容，并使用 `treeStatus=NOT_APPLICABLE`。因此：

- `currentRmpObjective` 是最后一个已求解受限 master 的值；不等于完整 LP bound，除非
  pricing、row、人工列和 model-version 门控全部通过。
- `lowerBound` 是上层允许显示为 `Proven LP Lower Bound` 的证书值；不完整 B&P 时保持
  `NaN`，避免把候选 global bound 伪装成 proven bound。
- `globalLowerBound` 是树状态的当前全局下界摘要；只有 `TreeStatus.OPTIMAL` 且所有
  用于关闭树的节点均有合法证书时，才可以支持完整 BCP 最优性声明。
- `openNodes`、两个 prune 计数和 `terminationReason` 必须与树队列的实时状态一致。
- 根节点也计入 `B&B Nodes Explored`；这保证 root-integral 和有子树两种运行的统计口径
  相同。

#### 17.10.4 已完成的 no-cuts 与 cut-aware root-fractional child tree 合同

这项合同已经在 `Verify.java --tiny-bp` 中落地；后续 Agent 应把它当作回归基线，
不要删除或改成只检查“创建过 child”的弱探针。当前实现顺序和证据如下：

1. `Verify.java` 在现有目录内构造 `tiny-fractional-pair-3`：3 个请求、容量 2、pickup
   早于 delivery、最多 2 辆车；不新增实例文件。
2. 真实 `BranchAndPrice.selectBranchingCandidates` 优先检查车辆数；该 root 的 fleet usage
   为非整数，因此直接生成 `Vehicles <= floor(z)` 和 `Vehicles >= ceil(z)`，不进入
   `SET_OUTFLOW` selector。车辆数整数时才执行 minimum-outflow subset search。
3. branching row contract 另行验证 vehicle/SET_OUTFLOW 的 floor/ceil、逐弧 coefficient，
   以及每个 parent integer solution 恰好满足一个 child；边界整数值使用闭区间语义。
4. 调用真实 `createChildNodes`，让两个 child 各自走 `ColumnGenerationSolver`；检查继承列
   和新列都使用同一个 `BranchingRule.routeCoefficient`。
5. 检查两个 child 的 branch dual 进入 `ResourceExtensionFunction` 后，完整路线满足：

   ```text
   sum(repairedArcRC) - repairedRouteDelta
       = direct route reduced cost including branch row
   ```

6. `BranchAndPrice.processNode` 只接受 `EXHAUSTIVE_PHASE_ONE` 不可行证明；limited pricing
   仍是 `INCOMPLETE`。每个 child 的 `CGStatus`、base/robust/branch 人工质量和
   model/solved version 保留在日志中。
7. 探针对 `BranchAndPriceResult.getColumns()` 做独立路线可行性、请求唯一覆盖和目标复算，
   不把 MILP 代码移入 pricing，也不把它当成论文算法替代。

实测验收：

```text
verify.bat --tiny-bp
3 nodes explored, open=0, TreeStatus=OPTIMAL
prunedByBound=0, prunedByInfeasibility=1
incumbent=42.099751242, served=3
```

第二个 probe 已把同一合同扩展到 active cuts：`tiny-cut-aware-fractional-5` 使用 21-route
independent enumeration、1 条 SR 和 1 条 robust GE row。root/down/up 的 `CGResult` 在
master dispose 前保存 active-row 快照和 constraint count；测试核对 row order/sense/RHS、
root objective 50、fleet 2.5、down Phase-I/branch artificial 0.5、up objective 60。真实 B&P
还核对每个已处理节点的预加载行读取次数、零 separation 调用、open/exact/limited/infeasible
counters、global LB 和 incumbent 路线。任一 child limited 仍必须停止 exact tree claim。

当前 CPLEX 和 fallback 都返回 3-node tree，但测试只要求 `explored>=3`：up LP 存在等价的
fractional optimal basis，其他求解器版本可以合法地继续创建孙节点。不能把某次 simplex
basis 选择写成算法正确性前提。`75d3830` 已在一个非同构 6-request fixture 上补出真实
`SET_OUTFLOW -> vehicle-count` 两层分支。`73de363` 先加入 single-cut-cap 生命周期诊断，
`5182a6a` 随后将它替换为默认 cap=60 的 8-request K3+C5 证书：唯一 violated triple
`{0,1,2}` 的 violation=0.5，chordless C5 在加 cut 后继续保持分数，root 与 child 的
active-row snapshot、exhaustive pricing、full-master objective 和 incumbent audit 同时闭合。
下一步是在默认 cap 下扩展到更深、多 cut 或更广实例。

#### 17.10.5 带 cuts 的 exact pricing 认证路线

cut-aware lower-bound gate 已对当前已认证的 SR、同时具备有效不等式证明与逐弧定价能力的
robust rows，以及支持 pricing dual 的 branch rows 解除；NG 仍被排除。`RobustRow` 的兼容
构造器只默认声明 directed-arc additive，validity 默认为 `NOT_CERTIFIED`。只有 RCI/2-path
生产分离器或显式经过 oracle 审计的 fixture 使用 `VALID_INEQUALITY_CERTIFIED`；等价 row
重复加入时保守合并两类能力，避免插入顺序升级证书。解除依据不是单个算例，而是以下证据链：

当前实测为 4 个“SR + 两条 robust（GE/LE）+ SET_OUTFLOW branch”固定 dual 组合
× 7 strategies，0 failures；SR-only、robust-only、branch-only 的 row 合同仍由前面的
独立检查覆盖。组合中的 SET_OUTFLOW_UP 右端为 0.4（取整后为 1），因此该 contract
对应一个可行的 tiny branch child；前面的 branching row contract 另行保留 2.4 的取整
测试。每个组合对 7 种 strategy 比较：

1. exhaustive elementary route enumeration 的最小 direct reduced cost；
2. labeling 返回的最小 direct reduced cost；
3. 所有返回路线的 arc-sum/merge correction/direct RC audit；
4. `PricingResult.exhaustive` 与 termination flags；
5. 各策略在默认 dominance 下的最小 RC 等价性；dominance 开关前后的
   route-set 对照仍待后续扩展。

6. 2 overlapping SR + 2 robust GE/LE + 2 aggregate branch rows 的 15-route full master 与
   7 种 CG strategy 在 objective、row order、dual sign、人工质量、modelVersion 上一致；
7. 严格 Phase-I/II 分别覆盖 base exact/limited、robust rescue/impossible、validity 未认证的
   Phase-II lower-bound 阻断、pricing dual 未认证的 Phase-I infeasibility 阻断和 branch rescue；
8. n=12 with 60 SR cuts/no-NG 实测 root `OPTIMAL`，目标与 no-cuts baseline 一致。

robust separation 本身仍是 deterministic heuristic；“行有效”与“活动行定价完整”是两个
独立 gate。带 SR/robust rows 的 fractional root/child tree 已由 `6135961` 增加代表性证书；
无 cuts 的真实两层 `SET_OUTFLOW -> vehicle-count` tree 已由 `75d3830` 闭合；`73de363` 关闭
未知 row 自动升级 exact 的风险；`5182a6a` 关闭默认 cap 下单一真实 SR separation 与 child
继承缺口。下一步是默认 cap 下更深/多 cut active-cut tree，以及论文全量 strategy/workload
矩阵。

#### 17.10.6 每轮修改和 Git 验收卡

每一轮只处理一个可验收问题，推荐提交信息和命令如下：

```powershell
Set-Location G:\optbp\PDPTW20260528\PDPTW20260528
git status --short --branch
git diff --check
& .\build.bat
& .\verify.bat --tiny-oracle
& .\verify.bat --tiny-bp
java -cp target\classes pdp.Verify --tiny-oracle
java -cp target\classes pdp.Verify --tiny-bp
& .\run.bat .\PDPTW_instances\RC\AA30_12.ll --bp --nocuts --nong --pricing=dynamic
git diff --stat
git add -- <本轮明确修改的文件>
git diff --cached --check
git commit -m "<一个可验收问题对应的聚焦提交信息>"
```

实际 `git add` 只列本轮确实修改的文件；若本轮没有改 README，就不能顺手暂存。提交前
必须确认 `git status --short` 中的 PDF、`paper_required`、`reference`、`lib`、`milp`、
`.agent` 仍是 untracked 且未进入 commit。每次提交后记录 commit id、build、oracle、
算例命令和结论；不要把历史输出复制成实时证据。

#### 17.10.7 论文级完成判据

只有下列条件全部满足，才可以把当前目标标记为“完整复现”：

1. 目标论文的双向 labeling、static/dynamic half-way、SS/SW dominance 和 merge 条件
   在 fixed-dual exhaustive oracle 上逐策略等价。
2. SR、rounded-capacity、2-path、branch rows 的 route coefficient、row sense、dual sign
   和 DTI/PTI repair 均有独立合同。
3. 每个 BCP node 都能区分 exact、limited、infeasible，且 limited node 不参与 bound prune。
4. 至少一个 root-fractional 实例真实创建、求解和关闭两个论文兼容 child。
5. 全树关闭前有 incumbent 可行性、目标复算、global lower bound 和 gap 的独立证据。
6. 论文实验所需统计至少能按 strategy、node、cut family 和 termination status 重现；
   只验证 1-2 个算例即可，不要求当前阶段跑完论文全量实例。
7. README 的差距矩阵、证据命令、限制说明和 Codenote 优化空间与源码同步。

在这些条件满足之前，最准确的表述是：**论文算法的核心实现、小规模数学合同、
SR tailored dominance、root-integral n=12/n=14、一个 active-row root-fractional child tree，
一个默认-cap K3+C5 真实 SR separation/child inheritance 证书、一个无 cuts 的两层 SET_OUTFLOW
tree 和 dynamic final-boundary route certificate 已复现；默认 cut 配置下更深/多 cut 的非整数树和
论文全量实验表仍在推进。**

## 18. 当前 HEAD 权威继续复现手册（2026-07-24）

本节是从当前工作树重新审计后写下的继续复现文档。它优先于前面带有历史
提交号、旧实验值或阶段性判断的文字。后续 Agent 如果只读一处，应读本节；
需要追溯细节时再回看第 17 节和对应源码。

当前 authoritative state：

```text
project: G:\optbp\PDPTW20260528\PDPTW20260528
branch: codex/pdptw-paper-reproduction
implementation checkpoint: d5ad291 fix: make RC plus provenance explicit
paper: Bidirectional labeling in column-generation algorithms for pickup-and-delivery problems.pdf
forbidden scope: Pattern/, reference/, milp/, lib/, .agent/
paper scope: main paper PDF and papers already supplied in paper_required/ only
```

老师的约束是继续在当前项目结构中复现，不能随意新增目录、平行 solver、
平行 master 或第二套测试框架。因此本节所有工作都映射到现有文件：

```text
src/main/java/pdp/labeling/BidirectionalLabelingSolver.java
src/main/java/pdp/labeling/ResourceExtensionFunction.java
src/main/java/pdp/labeling/Label.java
src/main/java/pdp/colgen/ColumnGenerationSolver.java
src/main/java/pdp/colgen/MasterProblem.java
src/main/java/pdp/cuts/CutManager.java
src/main/java/pdp/cuts/SubsetRowCut.java
src/main/java/pdp/branching/BranchAndPrice.java
src/main/java/pdp/branching/BranchingRule.java
src/main/java/pdp/solver/PDPTWSolver.java
src/main/java/pdp/solver/Solution.java
src/main/java/pdp/Verify.java
README.md
```

### 18.1 论文核心合同

目标论文的真正核心不是“能跑出一组路线”，而是：

1. set-covering / set-partitioning master 的 request rows 和 fleet row 给出 pricing dual；
2. pricing 是 PDPTW 的 elementary shortest path with resource constraints；
3. forward labeling 用 alpha=1，把 request dual 放在 pickup 侧，使 DTI 成立；
4. backward labeling 用 alpha=0，把 request dual 放在 delivery 侧，使 PTI 成立；
5. forward/backward 都能使用 strong dominance；
6. merge 时必须满足 completed disjoint、time compatible、open request compatible；
7. merge reduced cost 不能简单相加，必须加 open-request correction；
8. robust row dual 破坏 DTI/PTI 时，需要 Ropke-style potential repair；
9. SR cuts 是 non-robust cuts，必须以额外 parity/visit resource 进入 pricing；
10. branching 不能用普通 arc branch 作为论文主线，必须先 vehicle-count，
    再 vertex-subset outflow；
11. BCP 只有在每个用于 bound/prune 的节点都有 exact lower-bound certificate
    时，才能声称 integer optimal；
12. 实验统计比较的是 labeling strategies，而不是只比较最终路线可行性。

当前项目已经实现了 1-10 的主体接线；最大路线时长不再只在完整路线 merge 后重放，
backward label 已维护精确 suffix arrival function 并把它纳入 dominance。第 11 项已经有
vehicle-count、preloaded active-row、default-cap K3+C5 真实 separation/child inheritance、
SET_OUTFLOW -> vehicle-count 两层树，以及 `activeSrRows=2` 的 depth-2 exact tree 代表性闭环；
但尚不能外推到任意规模和所有大实例节点。第 12 项的 node/tree 统计管线现在由原 64-key
`PAPER_STATS v1` 与独立 39-key `PAPER_HEURISTIC_STATS v2` 组成，exact proof workload 与 heuristic
column-finding workload 不再混计，但论文全量 strategy/workload 表尚未批量复现。SR tailored
dominance 已按 Jepsen Proposition 6 在 elementary 模式闭合。未知 robust row 的 exact gate
已 fail closed：validity 与 pricing-dual capability 必须分别认证。随机化 2-path、RC/RC+
branch-before-cuts 和显式 `>=` child priority 已分别由 `71f9c32`、`b2e9e79`、`a39046e`
关闭。RC+ 输入派生和 provenance 随后由 `ec78cda`、`6f1a794`、`fd1159e`、`d5ad291`
闭合；reverse generator 因论文未公开 demand permutation/seed 明确排除。默认 separation 下
更广的多 cut fractional tree只属于可选代表性证据，未来新增 row family 则必须重新提供 validity
证明。用户已明确：全量 benchmark 数值和 Table 2/3 runner 不作为当前程序复现完成目标。

### 18.2 当前可声称事实

以下事实来自当前 HEAD 附近的实时 PowerShell 回归，不要用历史日志替代：

```powershell
Set-Location G:\optbp\PDPTW20260528\PDPTW20260528
$cplexJar = 'D:\Application_install\Cplex\cplex\lib\cplex.jar'
$cplexBin = 'D:\Application_install\Cplex\cplex\bin\x64_win64'
$env:Path = "$cplexBin;$env:Path"
$sources = @(Get-ChildItem src\main\java -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -cp $cplexJar -d target\classes $sources
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-oracle
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-bp
java -cp target\classes pdp.Verify --tiny-oracle
java -cp target\classes pdp.Verify --tiny-bp
java -cp "target\classes;$cplexJar" pdp.Main `
    .\PDPTW_instances\RC\AA30_12.ll --paper-exact --nodes=1 --time=120
```

当前结果：

| 命令/场景 | 当前结果 | 说明 |
|---|---|---|
| build | `Build done.` | 编译通过 |
| `--tiny-oracle` | 60 dual cases x 7 strategies = 420 pricing runs, 0 failures | 基础 pricing、SR、robust、branch、DTI/PTI、merge 和 backward duration dominance 小规模合同通过 |
| backward duration dominance | unsafe cost-42 route 因等待在 145 结束，超过 maxDuration=110；cost-44 route 在 105 结束且为唯一负列 | 七种策略均保留 `[0,3,4,1,2,5]`，CPLEX/fallback 同时通过；证明 suffix arrival function 进入 backward dominance |
| fallback `--tiny-oracle/--tiny-bp` | `java -cp target\\classes ...` 均为 0 failures / `OPTIMAL` | 两阶段 master、active-row snapshots 和三棵 fractional tree 同时通过自研 LPSolver |
| cut-aware fixed dual | 4 combined cases x 7 strategies, 0 failures | SR + GE robust + LE robust + SET_OUTFLOW 组合 arithmetic contract |
| multi-row cut-aware | 3 combined cases x 7 strategies, 0 failures | 2 overlapping SR + 4 GE/LE robust + vehicle-count + 2 SET_OUTFLOW；full baseline route-set 与 exhaustive oracle 一致，其余策略保持 exact min RC |
| active-row full master | 15 routes x 7 strategies，2 SR + 2 robust + 2 branch rows，0 failures | objective、row order、dual sign、model/solved version、三类人工质量一致 |
| `PAPER_STATS` LP contract | 2 fixed-schema rows，node + tree；有效/不完整 incumbent 两类场景通过 | 64 个固定 key、`Locale.ROOT`、`NA`、CSV escaping、aggregate identity、partial heuristic suppression |
| lexicographic Phase-I | exact/limited base、robust rescue/impossible/tolerance、branch rescue 全部通过 | 只有扣除 pricing tolerance 后下界仍为正的 exhaustive Phase-I 才能生成不可行证明 |
| dynamic final merge | 3 feasible routes；唯一负列 `[0,1,2,3,4,5]`，cost=8，direct RC=-0.1；`H_F=H_B=H=15` | FULL/FORWARD/BACKWARD/DYNAMIC-SS/SW 均只返回目标路线；last delivery=16、max forward expanded=10，排除 forward end-depot closure；双 backend 0 failures |
| `--tiny-bp` no-cuts | incumbent validator 0 failures；3 nodes, open=0, exact=2, limited=0, infeasible=1, `OPTIMAL`, value `42.099751242` | no-cuts root-fractional 生命周期基线 |
| `--tiny-bp` active rows | 21 routes；root 50/fleet 2.5；down Phase-I=0.5；up/tree value 60；当前 3 nodes, open=0, limited=0, infeasible=1 | 1 SR + 1 robust GE 的 root/down/up row snapshot、full-master/CG objective、真实 B&P 继承和 incumbent audit 同时通过 |
| `--tiny-bp` real SR lifecycle | 40 routes；默认 cap=60；K3+C5 唯一真实分离 `{0,1,2}`、violation=0.5；root `199.389262614624`/fleet 4；cut root `239.389262614624`/fleet 4.5；tree `243.511410091699`；3 nodes, open=0, limited=0 | exhaustive route-mask oracle 排除 C5 chords、跨 cluster 和三请求路线；root/child active SR snapshot、down Phase-I=0.5、incumbent/globalLB 双 backend 一致 |
| `--tiny-bp` SET_OUTFLOW | 30 routes；root 68.099751242/fleet 3/outflow 2.5；先 SET_OUTFLOW，再 vehicle-count；tree value/globalLB 84.199502484；5 nodes, open=0 | 两个 backend 均记录同一 `BranchEvent` 链：`S={1,2,3,4,5,6,7}` 的 `<=2/>=3`，再 `<=3/>=4`；down children 的 Phase-I 质量分别为 0.5/0.25 |
| n=12 no cuts/no NG | value `421.699417814`, 2 vehicles, 609 columns, 6 CG iterations, root LP integer | elementary baseline 的小实例 root 收口 |
| n=14 no cuts/no NG | value `498.490550213`, 3 vehicles, 715 columns, 7 CG iterations, root LP integer | 稍大一点实例 root 收口 |
| n=12 with SR cuts/no NG | tailored 默认；60 SR cuts, peak pool 635, 8 CG iterations, 7 pricing calls, 611 inserted columns；`OPTIMAL`, open=0, feasible=true，global LB `421.699417814` | tree `PAPER_STATS`：6 exhaustive + 1 route-cap call，10481 labels created，9527 merge pairs；该算例仍是 root integer，不替代 child-tree 证书 |
| n=14 with SR cuts/no NG | tailored 默认；60 SR cuts, peak pool 906, 7 CG iterations, 6 pricing calls, 878 inserted columns；`OPTIMAL`, open=0, feasible=true，global LB `498.490550213` | tree `PAPER_STATS`：5 exhaustive + 1 route-cap call，16595 labels created，23041 merge pairs；只作为稍大代表性实例 |
| n=16 with SR cuts/no NG | `AA40_16.ll`；tailored 默认；60 SR cuts, peak pool 1113, 7 CG iterations, 6 pricing calls, 1081 inserted columns；`OPTIMAL`, open=0, feasible=true，global LB `548.476572043` | tree `PAPER_STATS`：4 exhaustive + 2 route-cap calls，24047 labels created，61365 merge pairs；4 辆车、root integer，作为 n=14 之后的单实例扩大回归 |
| n=12 paper exact + ignore-open | `631b8b7`，`--paper-exact --nodes=1 --time=120`；`OPTIMAL`，objective/global LB=`421.699417814` | 11 heuristic calls 全为 non-exhaustive，1132 列，actual dominance=`HEURISTIC_IGNORE_OPEN/HEURISTIC_IGNORE_OPEN`；4 exact calls 全为 `COMPLETE/exhaustive`，actual dominance=`STRONG/STRONG`；10 SR rows，人工质量为 0 |

#### 18.2.1 单实例七策略 workload 基线

以下是同一 n=12 `AA30_12.ll`、`--bp --nocuts --nong`、同一 JVM/CPLEX 会话的单次
运行。七种策略都以 `OPTIMAL` 收口，global LB 均为 `421.699417814`；每个 tree 都有一次
`ROUTE_RETURN_LIMIT`，随后由 exhaustive pricing 关闭根节点，因此 tree 字段
`exhaustive=false` 不表示最终最优性证明缺失。时间仅作当前机器的诊断基线，不能写入
论文横向性能结论。

| strategy | CG / complete+limit | columns / peak | labels created | merge pairs | pricing ms | elapsed s |
|---|---:|---:|---:|---:|---:|---:|
| FULL | 5 / 4+1 | 675 / 699 | 53321 | 96637 | 1529 | 1.674 |
| STATIC-SS | 9 / 8+1 | 555 / 579 | 10884 | 5623 | 97 | 0.250 |
| STATIC-SW | 9 / 8+1 | 555 / 579 | 11052 | 5623 | 109 | 0.274 |
| DYNAMIC-SS | 6 / 5+1 | 585 / 609 | 8950 | 9424 | 92 | 0.275 |
| DYNAMIC-SW | 6 / 5+1 | 559 / 583 | 9079 | 9322 | 84 | 0.245 |
| FORWARD | 7 / 6+1 | 555 / 579 | 32746 | 4009 | 1046 | 1.178 |
| BACKWARD | 8 / 7+1 | 532 / 556 | 25815 | 2973 | 413 | 0.556 |

复跑命令使用现有入口，不新增批处理文件：

```powershell
$classPath = 'target\classes;D:\Application_install\Cplex\cplex\lib\cplex.jar'
foreach ($strategy in 'full','static','static-sw','dynamic','dynamic-sw','forward','backward') {
    java -cp $classPath pdp.Main .\PDPTW_instances\RC\AA30_12.ll `
        --bp --nocuts --nong "--pricing=$strategy"
}
```

因此，最准确的进度表述是：

```text
工程可运行核心: 约 96%-98%
严格论文级完整 BCP: 约 90%-93%
```

这个比例只是管理口径，不能替代下面的逐项验收。

### 18.3 论文条款到源码的差距矩阵

| 论文条款 | 当前源码位置 | 当前实现 | 证据强度 | 继续工作 |
|---|---|---|---|---|
| PDPTW node/request model | `PDPTWInstance`, `Node`, `Request` | 内部编号固定为 depot, pickup, delivery, end depot | 强：route checker + tiny instances | 不要用原始文件编号直接推断 pickup/delivery |
| Master rows | `MasterProblem` | request GE, fleet LE, robust rows, SR rows, branch rows；等价 robust row 保守合并认证状态 | 强：active-row full-master/CG objective/order/dual/version + node/tree active-family snapshots + 插入顺序反例 | 新 row family 的 validity 证明 |
| Artificial columns | `ColumnGenerationSolver`, `MasterProblem` | 严格 Phase-I/II；base、robust、branch 三类人工变量；初始化只保留 RouteChecker 可行 single routes，不再加入消耗车辆的空路线 | 强：exact/limited/rescue/impossible/tolerance + 未认证 row fail-closed + active-row down-child 0.5 contract + PAPER_STATS maxima | 默认 cut cap 下扩大 active-cut tree 证书 |
| Forward alpha=1 | `ResourceExtensionFunction` | pickup-side dual split | 强：tiny direct RC audit | 扩展到更多 cut combinations |
| Backward alpha=0 | `ResourceExtensionFunction` | delivery-side dual split | 强：tiny direct RC audit | 补 backward load 口径专门合同 |
| DTI/PTI repair | `ResourceExtensionFunction.rebuildArcCosts` | robust/branch arc dual 后做 potential repair | 强：fixed dual + multi-row + active-row master/child oracle | 新 row family 逐类 pricing-dual 审计 |
| Weak/strong/heuristic dominance | `Label.dominates`, `BidirectionalLabelingSolver` | exact strong: completed subset + open subset；exact weak: open equality；heuristic ignore-open 仅跳过 open 比较，保留 cost/time/load/completed/NG/SR/duration guards | 强：direct counterexamples + 全弧 A/B + exact oracle + 双 backend | 论文 workload/batch dominance 统计 |
| SR resource | `SubsetRowCut`, `Label`, `ResourceExtensionFunction` | forward pickup count、backward delivery count、完整计数 merge correction、residue dominance | 强：3 dual x 7 strategies x 2 modes；双 backend | NG 保持 conservative；不外推非 elementary 证明 |
| Robust cuts | `CutManager.RobustRow` | directed coefficient、GE/LE sense、dual propagation；validity/pricing-dual 双认证；未知 row 默认 fail closed；2-path 使用可复现逐弧随机 greedy、严格 flow 边界和 feasibility cache | 强：Phase-I/II blocker、2-path randomized/replay/cache/fail-closed contract、等价行保守合并 | 新 family 仍需单独 validity 证明；大集合 exact feasibility 仍受 fail-closed state cap 保护 |
| Static half-way | `BidirectionalLabelingSolver` | time midpoint and merge candidate filter | 中强：tiny boundary cases | paper Table 1/2 统计 |
| Dynamic half-way | `BidirectionalLabelingSolver.solveDynamicPricing` | pending label 数选方向，`H_F` 单调下降、`H_B` 单调上升，最终 midpoint merge | 强：420-run oracle + 唯一负 RC 非仓库 boundary merge | 论文 workload/批量 dominance 统计 |
| Merge formula | `BidirectionalLabelingSolver.mergeCorrection` | request + SR + repair correction | 强：direct RC audit | 多 active row route-set oracle |
| Pricing completeness | `PricingResult` | explicit termination/exhaustive/limits + Phase-I proof kind + exact blocker detail | 强：mixed-row + active-row master/child + Phase-I validity/pricing-dual 反例 | 扩大默认 active-cut tree 覆盖 |
| CG lower-bound gate | `ColumnGenerationSolver.solve` | 允许已认证 SR、validity+pricing-dual 双认证 robust、additive branch rows；拒绝 NG/未认证 rows/unsupported branch | 强：full-master、n=12 60-SR root、fractional cut-aware child、Phase-I/II fail-closed | 新 row family 逐类证明 validity |
| Branch rows | `BranchingRule`, `BranchAndPrice`, `MasterProblem` | vehicle count + SET_OUTFLOW floor/ceil；BranchEvent 保存实际 selector 决策；RC/RC+ 使用 Stage A/Stage B；paper profile depth-first 且显式优先 `>=` child | 强：row/CG contract + 真实两层 SET_OUTFLOW tree + RC 两阶段/profile/node-selection contract | 继续扩大默认 separation 下的非整数树代表性覆盖 |
| B&P incumbent | `BranchAndPrice` | 统一 validator：binary theta、真实路线/弧成本、唯一覆盖、fleet、branch rows、objective audit | 强：三棵 `--tiny-bp` tree + n=12/n=14 | 维持 validator 回归并累计统计 |
| B&P tree status | `BranchAndPrice`, `Solution` | TreeStatus/open/prune/global LB/reason + exact/limited/infeasible counters；每个实际 CG 节点保存不可变 NodeRunStats，整树累计 PricingAggregate | 强：四类 tiny tree（含 default-cap K3+C5 真实 separation）+ depth=2/2 SR rows node-sum/tree invariants + n=12/n=14/n=16 rows | 默认 separation 下更广或更大非整数 active-cut tree |
| Experiment tables（可选，不计当前完成度） | `PricingAggregate`, `NodeRunStats`, `ExperimentStatsRow` | LP 输出 node/tree；B&P 输出每个 CG node + tree；64-key exact `PAPER_STATS v1` 与 39-key `PAPER_HEURISTIC_STATS v2` 固定 schema、逐 node/tree 配对 | 强：双 backend schema/aggregate contract + n=12 paper profile 实际两级输出 | Table 2 same-dual replay runner 和 Table 3 全量 manifest 仅在以后要求复现实验表时实现 |

#### 18.3.1 论文逐页复审后的真实剩余实现队列

本表只记录会改变“论文算法是否已经实现”的事项，不把单纯代码美化、全量跑表或
未来研究方向混入 correctness 队列。来源以主论文期刊页码为主，robust separation 和
branching 的细节再以 `paper_required/ropke2009.pdf` 为准。

| 优先级 | 论文来源与要求 | 当前源码事实 | 尚缺实现 | 必须修改的现有位置 | 验收证据 |
|---|---|---|---|---|---|
| 已关闭 P0 | PDPTW pricing 的时间资源必须在标签支配前保持可延伸性 | 旧实现 backward label 只有 latest-time，最大路线时长只在 merge 后重放 | `b1c5207` 已加入 `F(t)=max(t+a,b)` 的 exact suffix arrival function；只有 `a,b` 同时不劣才允许 backward dominance | `Label`, `ResourceExtensionFunction`, `BidirectionalLabelingSolver`, `Verify` | cost-42 路线结束于145并超时；cost-44 路线结束于105且为唯一负列；7策略、CPLEX/fallback、完整路线 oracle 全通过 |
| 已关闭 P1 | 主论文期刊526 Computational setup：heuristic pricer 使用 arc-reduced networks，最终仍需 exact pricing 收口 | `27f987e` 在现有 pricer 内加入 dual-dependent forward/backward arc masks、`HEURISTIC_ARC_REDUCED` 和 model-version context；`e32bc07` 接入 paper profile、node/tree workload 与独立输出 | 已关闭 arc-reduced 主体：heuristic 无新列或只有重复列时必须立刻 unrestricted exact；heuristic 永远 non-exhaustive，不能给 lower bound/infeasibility/optimality | `BidirectionalLabelingSolver`, `ColumnGenerationSolver`, `SolverConfig`, `Solution`, `Verify` | K=0 故意漏唯一负 pair，exact 同 version 找回；双 backend 420-run oracle 与 tiny B&P 通过；n=12 objective/globalLB=`421.699417814`，heuristic=12 calls、exact=7 exhaustive calls |
| 已关闭 P1 | 主论文期刊527：完整 BCP 实验的 heuristic pricing 额外使用忽略 open requests 的 heuristic dominance | `631b8b7` 在原 `Label`/pricer 中加入独立 `HEURISTIC_IGNORE_OPEN` 和配置开关；只跳过 dominance 的 open equality/subset 条件 | 已关闭：只在 `HEURISTIC_ARC_REDUCED && ignoreOpen=true` 生效；exact pass 恢复 `STRONG/WEAK`，其 completed/time/load/duration/SR/NG guards 均保留 | `Label.DominanceMode`, `BidirectionalLabelingSolver`, `ColumnGenerationSolver`, `SolverConfig`, `Solution`, `Verify` | direct open-set 反例；同一全弧/context A/B 的 labels created `208->157`、ignore-open dominated=70；exact min RC=-3 与 oracle 相同；双 backend 420-run/tiny B&P；n=12 paper profile objective/LB=`421.699417814` |
| 已关闭 P1 | 主论文期刊525：SR 仅取 `l=2, |U|=3` 并直接枚举分离 | `35ca554` 已移除 `avail.size()>40` 断点，用 pair/triple activity 精确计算 `pair(a,b)+pair(a,c)+pair(b,c)-2*triple(a,b,c)`，并只保留剩余 cap 所需的最佳候选 | 已支持全部请求规模；后续只需在真实大列池上继续观察分离耗时 | `CutManager`, `Verify` | 41-request synthetic RMP 唯一分离已知 violated triple；重复、排序、cap=60、CPLEX/fallback tiny oracle 均通过 |
| 已关闭 P1 | 主论文期刊525-526、Ropke 2009 §6.2.2：RCI 后 2-path；2-path 使用 randomized greedy growth、flow>3 停止和 exact feasibility test | `71f9c32` 从当前 columns/solution 构造 directed fractional arc-flow；paper profile 每个 customer start 运行5次，逐 trial/逐真实路线弧使用可复现 iid `U[0,0.3]`；真实 `<2`/`>3` 边界不受噪声影响；complete/incomplete feasibility 均按 set 缓存 | 已关闭；seed、trials、noise、state cap 和实现选择写入 `SOLVER_CONFIG`，engineering/Verify 默认仍为 noise=0、单 trial | `CutManager`, `SolverConfig`, `Verify` | 同 seed 固定 trace/row signature、不同 seed trace、deterministic fallback、严格 flow stop、complete/incomplete cache、状态限额 fail-closed；双 backend 420-run/tiny B&P；RC n=12 OPTIMAL=`10440.742756498` |
| 已关闭 P1 | 主论文期刊526 §2.4 与 Ropke 2009 §6.3：先 vehicle-count，再 set-outflow；RC 系列车辆数分数时先 branch，车辆数整数后才分离 cuts；同层优先 `>=` child | `b2e9e79` 已实现 RC/RC+ Stage A/Stage B；`a39046e` 增加独立 DFS priority，右侧 `>=` child 不再依赖 node id 偶然顺序 | 已关闭代表性程序合同；Stage A/Stage B workload 合并为一个 node snapshot，limited/artificial node 不分支不剪枝 | `BranchAndPrice`, `BranchNode`, `SolverConfig`, `Verify` | CPLEX/fallback tiny B&P；Stage A/Stage B 调用与 row inheritance；depth-first 第二个处理节点明确为 up branch；RC n=12 root certified |
| 已关闭 P1（代表性证书） | exact BCP 的每个 prune/global LB 节点都必须有 exhaustive pricing | tiny 四类树、root-integral n=12/14/16，以及 depth=2、2 active SR rows 的 5-node tree 已有证书 | 代表性验收已关闭；仍需把相同不变量扩展到默认 separation 动态产生多 cut 的更大非整数树，limited child 必须继续保留 open | `BranchAndPrice`, `Verify` | objective/globalLB=`84.199502484`；每个 NodeRun `activeSrRows=2`，depth-2 `activeBranchRows=2`，PROVEN/INFEASIBLE 节点 final pricing 均 `COMPLETE/exhaustive` |
| 已关闭 P2 | 目标论文的 Righini-Salani half-way candidate test：终点或 `t_f>h` 才进入 forward merge candidate；完整路径 key 只做安全去重 | `BidirectionalLabelingSolver.isForwardMergeCandidate` + `finishPricing` | 已按论文条件实现；critical-resource indexing 不是目标论文的 correctness 缺口，只是可选性能优化 | `BidirectionalLabelingSolver`, `Verify` | static/dynamic boundary、crossing、final-merge 和 exact route-set oracle 通过 |
| 非完成目标 | 主论文六组实例与 Table 2/3 benchmark | 程序已具备结构化 node/tree statistics 和显式 paper instance group；用户明确不把全量 benchmark 数值作为复现完成目标 | 不要求实现或运行 220-instance 全量结果；只保留 1-2 个代表算例验证程序机制。same-dual runner 仅在以后确有实验需求时再做 | 现有 `Main`, `Verify`, `Solution` | 不参与当前程序复现百分比；不得用未跑 benchmark 否定已经实现的算法机制 |
| 非目标 | 主论文结论把 ng-path 列为未来研究，且警告 PDP 非 elementary dominance 异常 | 当前 `NGRouteManager` 仍由 `completed` 永久禁止重访，不是标准 ng-route relaxation | 不得把它计入主论文已复现比例；paper exact profile 必须 `--nong` | `Main`, `ColumnGenerationSolver`, README | n>12 paper profile 的 exact gate 不再被 `ngEffective` 阻断 |

下一轮按以下顺序快速推进，每项仍独立提交：

1. **已关闭：SR scale-up**：`35ca554` 已去掉 `avail.size<=40` 的功能断点，并用
   pair/triple activity 预计算恢复论文 triple separation。
2. **已关闭：paper exact profile**：`dfa6330` 已固化 BP、elementary、SR+robust、Bi-Dy-SS、
   depth-first 和全部 pricing 限额，并输出结构化 `SOLVER_CONFIG`。
3. **已关闭：完整论文 pricing heuristic**：`27f987e`/`e32bc07`/`631b8b7` 已完成 arc mask、
   ignore-open dominance、non-exhaustive heuristic pass、exact fallback、model-version gate、
   独立配置和 actual dominance workload。
4. **已关闭：代表性树级扩大证书**：现有 6-request fixture 已在 2 active SR rows 下关闭
   depth=2、5-node 树；后续只扩大默认 separation/真实大实例覆盖，不再重复同构 fixture。
5. **已关闭：RC-family 两阶段节点调度**：`b2e9e79` 已在继承 rows 下执行 Stage A；车辆数
   分数时立即 vehicle branch，车辆数整数时才进入 `RCI -> 2-path -> SR` Stage B 并重解。
6. **已关闭：随机化 2-path 协议**：`71f9c32` 已实现 `[0,0.3]`、per-customer 多 trial、固定
   seed、feasibility cache、严格 flow 边界和状态限额 fail-closed。
7. **已关闭：RC+ 输入派生**：`ec78cda`/`6f1a794` 完成数据层和 paper group 接线，
   `fd1159e`/`d5ad291` 补齐 provenance、配置和完整回归。reverse 只读取明确提供的文件；不实现
   论文未公开 demand permutation/seed 的 reverse generator。
8. **验证口径**：后续算法提交只跑 tiny 双后端和 1-2 个代表算例；Table 2/3 不计入当前完成度。

每个 Agent 开始前必须先回答：本轮修改关闭上表哪一行、exact/heuristic 边界在哪里、
哪个命令能证伪错误实现、会修改哪些已有文件。若回答不清楚，不得先写代码。

##### 18.3.1.A 已关闭实施卡：RC/RC+ 两阶段节点调度

论文一般节点顺序是 `RCI -> 2-path -> SR -> branching`，但 RC、RC+、RC reverse 和
RC+ reverse 是明确例外：先尝试 vehicle-count branching，再分离 cuts。这个例外不能通过
简单交换 `separateCuts()` 和 `selectBranchingCandidates()` 两行实现，因为车辆数判断前仍需
一个当前、exhaustive、包含继承 rows 的 RMP 解。正确节点生命周期应为：

```text
Stage A: inherited-row exact CG
  -> 保留 parent 已有 SR/robust/branch rows
  -> 禁止新增 RCI/2-path/SR rows
  -> unrestricted exact pricing 关闭当前模型
  -> 若 incomplete/artificial mass>0: 保留 open，不能 branch/prune
  -> 若 fleet activity fractional: 立即 vehicle-count branch
  -> 若 fleet activity integer: 进入 Stage B

Stage B: full cut-and-price
  -> 以 Stage A columns 和同一 inherited rows warm start
  -> 允许 RCI -> 2-path -> SR separation
  -> 每次新增 row 后重解并重新取得 exact certificate
  -> cuts exhausted 后才允许 SET_OUTFLOW branch 或接受整数 incumbent
```

必须在现有类中落地，不新增平行 solver：

1. `Main`/`SolverConfig`：增加显式 paper instance group 配置。正式实验以 CLI/profile 明确的
   `RC|RC_PLUS|LL|RC_REVERSE|RC_PLUS_REVERSE|LL_REVERSE` 为准；文件名推断只能作为有日志的
   fallback，不能静默把 `t_`/probe 算例归入论文组。
2. `ColumnGenerationSolver`：区分“活动 cuts 是否进入 master/pricing”和“本次 solve 是否允许
   新 separation”。Stage A 必须关闭后者，不能用现有 `enableCuts=false` 清掉继承 rows。
3. `BranchAndPrice.processNode()`：在同一 node 内执行 Stage A/可选 Stage B。若调用两次 CG，
   `PricingAggregate`、CG iterations、inserted columns 和 peak pool 必须按 sum/max 规则合并；
   node 的最终 objective/lower bound/model version 必须来自最后实际生效的 stage。
4. `NodeRunStats`：优先扩展现有 nested snapshot，记录 `stageACalls/stageBCalls` 或等价状态；
   不新建第二套 node stats。Stage A 后立即 branch 的 node 仍只有一个 node row，但其 exact
   workload 必须完整保留。
5. depth-first child order：Ropke 2009 明确先探索 `>=` branch。当前实现依赖“right child 的
   node id 较大”才偶然先出队；应让 comparator 或显式 child priority 读取 branch direction，
   不能继续依赖 node id 副作用。

最小证伪测试继续写入 `Verify.java`：

1. RC-group root 的 fleet activity=2.5，且同一解存在 violated SR/robust candidate：断言 Stage A
   separation calls 全为 0，第一事件是 vehicle branch。
2. 同一 fixture 切到 LL-group：断言先产生 `RCI -> 2-path -> SR` 调用，再决定 branch。
3. RC-group fleet activity 为整数：断言 Stage B 被执行，新增 rows 后 model version 改变，最终
   exact pricing context 等于最终 solved version。
4. parent 已有 SR/robust rows：Stage A 必须保留 row count、dual layout 和 pricing arithmetic。
5. Stage A limited 或 artificial mass 未归零：不得创建 child，也不得按下界剪枝。
6. depth-first 同深度两个 child：`>=` child 的 node run 必须先于 `<=` child；CPLEX/fallback
   均验证，不以创建 id 偶然顺序代替合同。

##### 18.3.1.B 随后实现卡：论文随机化 2-path separation

Ropke and Cordeau (2009) §6.2.2 的原文参数是：选择下一个节点时，对每个 fractional
`x_ij` 加独立的 `U[0,0.3]` 随机数；每个 customer 作为 singleton start 多次运行；真实
`x(delta+(S)) > 3` 时停止扩展；当真实 outflow `<2` 时调用 exact ordered feasibility test；
已检查集合使用 hash cache。当前 `CutManager` 只实现 noise=0、每 seed 一次，因此只能称为
deterministic engineering variant。

推荐在现有文件中的实现边界：

1. `SolverConfig` 增加 `pdp.cuts.twoPath.randomSeed`、`trialsPerSeed`、`noiseMax`、`maxStates`。
   paper profile 的 `noiseMax` 必须为 `0.3`；论文没有给出 seed 和“several times”的精确次数，
   因此 chosen seed/trials 必须写入 `SOLVER_CONFIG`，不能伪称为论文未公开参数。
2. `CutManager.separateTwoPathCuts()` 先从当前 columns/solution 构造 directed fractional arc-flow
   matrix。真实 violation 和 stop test 始终使用未扰动 flow；噪声只用于 greedy next-node score。
3. 每个 `(separationRound, customerSeed, trial)` 使用可复现的独立随机流；建议使用 JDK
   `SplittableRandom`，禁止 `Math.random()` 和与遍历顺序耦合的全局 mutable RNG。
4. `checkedSets` 不只做 duplicate suppression，还保存 `TwoPathFeasibility`。只有
   `complete=true && feasible=false` 才能生成 cut；`complete=false` 必须 fail closed，不能因
   多次 trial 都超限而被投票成 infeasible。
5. row 的 family、sense、rhs、directed arc coefficients、validity 和 pricing-dual capability
   继续走现有 `RobustRow.certifiedArcAdditive()`，随机化不能改变 row 数学定义。

验收必须覆盖：相同 seed/config 的候选顺序和最终 row signatures 完全一致；不同 seed 至少在
一个合成 fractional graph 上改变 growth 顺序；`noiseMax=0,trials=1` 恢复当前 deterministic
结果；同一 set 的 ordered feasibility 最多求解一次；maxStates 超限不生成 cut；双 backend
的 row coefficient、DTI/PTI repair、exact min RC 和最终 objective 不变。真实算例仍只跑一个
n=12 和一个 n=14，不在该提交中启动 220-instance 全量实验。

##### 18.3.1.C 可选归档实验卡：Table 2 same-dual 与 Table 3 BCP

本卡不参与当前程序复现完成度，仅在以后明确要求复现论文实验表时启用。主论文有两套不同
协议，不能混成“六次独立运行”：

1. Table 2 pricing comparison：在同一 master 运行的每个 pricing iteration，冻结相同 request/
   fleet/SR/robust/branch dual 和 active rows，用 Fw-S、Bw-S、Bi-St-SW、Bi-St-SS、Bi-Dy-SW、
   Bi-Dy-SS 六策略只读回放同一个 ESPPRC。驱动 CG 的策略仍只有一个；其余 replay 不能插列、
   改 modelVersion、改 cut manager 或改变后续 BCP 路径。
2. Table 2 计时筛选：只有六个策略在该 pricing snapshot 上都耗时 `>0.1s` 才进入几何平均；
   每个实例总时限 2 小时。若 LP/树未完成，只使用所有策略共同完成的 snapshot 前缀。
3. Table 3 overall BCP：六种策略分别独立运行完整 BCP，时限每实例 1 小时，分组为
   RC(40)、RC+(40)、LL(30)、RC reverse(40)、RC+ reverse(40)、LL reverse(30)，合计220。
   平均时间只覆盖至少一个算法求得 proven optimum 的实例；未完成算法按 1 小时计时。
4. 当前提交级验证仍遵守用户要求，只跑 n=12 加一个稍大算例。全量 Table 2/3 只在 runner、
   group dry-run、same-dual invariant 和输出 schema 先通过后执行。

优先扩展现有 `Main`、`ColumnGenerationSolver`、`Verify` 和 `Solution`。若确实需要实验 manifest，
必须先证明现有实例命名/CLI 无法无歧义表达220个文件，再单独申请新增；不得用递归目录全扫
代替 manifest。每一行结果至少保存 Git commit、完整 `SOLVER_CONFIG`、backend、JVM、CPU、
schema version、instance group、strategy、time limit、tree status 和 exact/heuristic aggregates。

#### 18.3.2 `dfa6330` / `e32bc07` / `631b8b7` paper exact profile 合同

两个等价入口为：

```powershell
& .\run.bat .\PDPTW_instances\RC\AA30_12.ll --paper-exact
& .\run.bat .\PDPTW_instances\RC\AA30_12.ll --profile=paper-exact
```

没有额外 JVM 属性或 CLI 覆盖时，profile 的默认合同为：

```text
profile=PAPER_EXACT_BCP
branchAndPrice=true
cuts=true
robustCuts=true
ngRoutes=false
pricingPipeline=ARC_REDUCED_THEN_EXACT
heuristicPricing=true
heuristicMaxArcsPerNode=8
paperArcReduced=true
heuristicIgnoreOpen=true
paperIgnoreOpen=true
paperHeuristic=true
pricingStrategy=BIDIRECTIONAL_DYNAMIC
srDominance=TAILORED
nodeSelection=DEPTH_FIRST
branchPriority=VEHICLE_THEN_SET_OUTFLOW
cutOrder=RCI_2PATH_SR
pricingTimeLimitMs=-1
maxLabels=0
mergeTimeLimitMs=-1
maxMergePairs=0
maxRoutesPerIter=0
cgMaxIterations=2147483647
maxBranchNodes=2147483647
timeLimitSeconds=3600
```

`BIDIRECTIONAL_DYNAMIC` 对应论文六策略中的 Bi-Dy-SS，而不是诊断基线 `FULL`。profile
拒绝 CLI `--pricing=full`、`--nocuts`、非 TAILORED SR dominance 和未知参数；仍允许显式选择
其余六种论文策略、`--nodes`、`--time`、`--depth-first` 或 `--best-bound`。系统属性和 CLI
覆盖后的实际值必须以启动时打印的单行 `SOLVER_CONFIG` 为准，正式实验应将该行与 Git commit
一起保存。

当前 profile 选择 `ARC_REDUCED_THEN_EXACT`：每个 Phase-II RMP 先在当前 dual/model version
构造 K=8 的 forward/backward arc-reduced network；若 heuristic 插入新列就重解 RMP，若没有
真正新列则立即运行 unrestricted exact pass。只有 exact pass 的 `COMPLETE + exhaustive +
pricingContextVersion==solvedVersion` 能给 lower bound、Phase-I infeasibility 或 `LP_OPTIMAL`。
`paperArcReduced=true` 表示论文第 526 页的 arc-reduced 主体已实现；
`heuristicIgnoreOpen=true,paperIgnoreOpen=true,paperHeuristic=true` 表示第 527 页忽略 open
requests 的 heuristic dominance 已接通并实际记录，但它只属于 non-exhaustive heuristic pass。
RC/RC+ 系列的特殊控制流已由 `b2e9e79` 接通：Stage A 先在继承 rows 下完成 exact CG，
车辆数分数时立即 vehicle branch；车辆数整数时才执行 `RCI -> 2-path -> SR` Stage B。
`a39046e` 进一步用独立 DFS priority 保证同层 `>=` child 先处理，不依赖 node id 副作用。

`Verify.checkPaperExactProfileContract` 已检查 profile 默认值、Bi-Dy-SS、TAILORED、depth-first、
K=8、unrestricted exact fallback limits、raw/derived ignore-open 配置和 `SOLVER_CONFIG` 字段。
统计合同还固定检查旧 `PAPER_STATS v1` 64 键不变、新 `PAPER_HEURISTIC_STATS v2` 39 键、
heuristic `exhaustiveCalls=0`、actual dominance mode、node-to-tree 求和以及 exact/heuristic
columns 不混计。以下四个 PowerShell 工作流
在 CPLEX 与 fallback 两个 backend 均已通过：

```powershell
$cplexJar = 'D:\Application_install\Cplex\cplex\lib\cplex.jar'
$env:Path = 'D:\Application_install\Cplex\cplex\bin\x64_win64;' + $env:Path
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-oracle
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-bp
java -cp 'target\classes' pdp.Verify --tiny-oracle
java -cp 'target\classes' pdp.Verify --tiny-bp
```

#### 18.3.3 两级定价的实现合同、证明边界和接手说明

本节是后续 Agent 修改 two-level pricing 时必须保持的最小合同。实现仍位于原有
`BidirectionalLabelingSolver` 和 `ColumnGenerationSolver`，没有新增第二套 pricer，也没有
改变 master、branch tree 或目录结构。

Phase-II 控制流为：

```text
solve current RMP version v
  -> install duals/active SR/robust/branch rows
  -> HEURISTIC_ARC_REDUCED(v, K)
       -> inserted new column(s): invalidate pricing snapshots, re-solve RMP
       -> no insertion / duplicates only / heuristic limited:
            EXACT_UNRESTRICTED(v)
              -> inserted new column(s): invalidate snapshots, re-solve RMP
              -> no negative column + exhaustive + version==v:
                   allow Phase-I proof or LP lower-bound certificate
              -> limited / stale / unsupported row family:
                   keep node incomplete; never prune as exact
```

Phase I 直接跳过 heuristic。原因不是 heuristic 不能生成可行列，而是 Phase-I artificial
residual 要成为 infeasibility proof 时，必须由 unrestricted elementary pricing 排除所有可改善
列；先跑 heuristic 不提供证明价值，只增加统计和状态分支。

两个 pass 的语义不可互换：

| 字段 | `HEURISTIC_ARC_REDUCED` | `EXACT_UNRESTRICTED` |
|---|---|---|
| arc mask | 当前 dual 下动态构造，K 为每个实际 request-extension origin/destination 的预算 | 不使用 mask |
| termination | 无资源限额时为 `HEURISTIC_COMPLETE` | 无资源限额时为 `COMPLETE` |
| `exhaustive` | 永远 false | 仅所有 pricing/merge/route limits 都未触发时 true |
| model context | 保存本次 RMP `solvedVersion`，用于审计 | 必须等于最终用于证书的 `solvedVersion` |
| 可插列 | 是 | 是 |
| 可证明 no-negative | 否 | 是，但还要满足 exact gate |
| 可证明 Phase-I infeasible | 否 | 是，但 artificial lower bound、row validity 和 version 必须同时通过 |
| 可生成 LP/global LB | 否 | 是 |

arc mask 只为实际会进入八类 request extension 的有向弧分配 K 个名额：forward origin 是
start/request node、destination 是 pickup/delivery；backward origin 是 pickup/delivery、
destination 是 request/end node。depot closure 继续走原来的静态可行性和 branch-forbid 检查，
不消耗 K。每个请求的 forward `start->pickup, pickup->delivery` 与 backward
`pickup->delivery, delivery->end` 静态骨架优先保留；branch-forbidden arcs 不进入候选或保留
统计。排序键为 repaired forward/backward reduced arc cost，再以 node id 打破平局，因此同一
dual、同一模型版本和同一 K 下结果可重复。

K=0 回归是这一合同的最强小反例：heuristic 只剩单请求骨架，故意漏掉唯一负的双请求路线；
exact pass 在同一 context version 下必须找回该路线。当前 fixture 的观测为：

```text
heuristic retained/candidate = 4/14 forward, 4/14 backward
mask rejected = 8
heuristic = HEURISTIC_COMPLETE, exhaustive=false
exact recovered [0,3,4,1,2,5], cost=44, reduced cost=-1
CG exact-only objective = two-level objective = 44
CG lower bound = 43.999998
exact calls=2, heuristic calls=2
```

任何新增列、cut 或 row 都会提升 `modelVersion`。旧 `lastPricingResult` 和
`lastHeuristicPricingResult` 必须在下一次 RMP 解、heuristic 插列和 exact 插列后失效；不能让
iteration/time limit 结束后的同步 RMP 携带旧 version 的 `COMPLETE` 快照。最终 lower-bound gate
同时检查 pass、exhaustive、pricing context、`modelVersion==solvedVersion`、三类 artificial
mass 和所有 active row family 的 validity/pricing-dual capability。

统计有意拆为两个固定 schema：

1. `PAPER_STATS,schemaVersion=1` 保持原 64 键和顺序，全部解释为 unrestricted exact/proof
   pricing workload。旧脚本可以继续使用。
2. `PAPER_HEURISTIC_STATS,schemaVersion=2` 固定 39 键，除 calls、termination buckets、
   generated/duplicate columns、routes、labels、merge/time、candidate/retained arcs 和 mask
   rejections 外，还记录 actual `forwardDominance/backwardDominance/srDominance`。每个 node
   exact 行后紧跟对应 heuristic 行，最后是 tree exact/heuristic 两行。
3. heuristic `exhaustiveCalls` 必须恒为 0，`pricingCalls = exhaustiveCalls +
   nonExhaustiveCalls`。heuristic generated+duplicate 不能超过 routes returned；retained 不能超过
   candidate；所有 node heuristic aggregates 逐字段求和后必须等于 tree aggregate。
4. `BranchAndPriceResult.getCumulativeInsertedColumns()` 和 duplicate 总数使用 exact+heuristic；
   旧 `PAPER_STATS.generatedColumns` 仍只表示 exact 插列，不能静默改变口径。

真实 n=12 paper profile 的当前证据为：

```text
instance=PDPTW_instances/RC/AA30_12.ll
profile=PAPER_EXACT_BCP
treeStatus=OPTIMAL, open=0
objective/globalLB=421.699417814
heuristic calls=11, generated columns=1132, exhaustiveCalls=0
heuristic actual dominance=HEURISTIC_IGNORE_OPEN/HEURISTIC_IGNORE_OPEN
exact calls=4, generated columns=78, exhaustiveCalls=4
exact actual dominance=STRONG/STRONG
active SR rows=10, positive artificial mass=0
peak column pool=1234
```

这个结果证明 profile、统计和 exact fallback 在一个真实算例上共同工作；它不证明 K=8 对所有
实例最快，也不替代论文六策略和 220-instance 表。后续 Agent 若调整 K、arc score、mask
更新、route batch 或 dominance，必须至少保留：K=0 漏列反例、双 backend tiny oracle、双
backend tiny B&P、n=12 objective/LB、64-key exact v1、39-key heuristic v2 和 node/tree
aggregate 合同。

ignore-open 已由 `631b8b7` 关闭。后续修改必须保持它的隔离边界：只有
`HEURISTIC_ARC_REDUCED && pdp.pricing.heuristic.ignoreOpen=true` 才能使用
`HEURISTIC_IGNORE_OPEN`；`EXACT_UNRESTRICTED` 必须继续使用原 `STRONG/WEAK` 的完整
completed/open 条件。A/B 回归还必须保持同一全弧、同一 pricing context、heuristic 永远
non-exhaustive、exact min RC 与独立 oracle 相同。

### 18.4 当前源码职责边界

| 文件 | 应该改什么 | 不应该改什么 |
|---|---|---|
| `ResourceExtensionFunction` | arc reduced cost、dual split、DTI/PTI repair、extension REF | master row 生命周期和 tree status |
| `Label` | dominance resource 比较 | pricing queue、merge、RMP dual |
| `BidirectionalLabelingSolver` | forward/backward labeling、half-way、merge、pricing status/stats | RMP row 添加、cut separation |
| `SubsetRowCut` | SR coefficient、transition、merge correction | separation heuristic |
| `CutManager` | SR/RCI/2-path separation 和 robust row data | column generation loop |
| `MasterProblem` | row order、column coefficients、dual extraction、Phase-I artificial | label dominance |
| `ColumnGenerationSolver` | RMP -> cuts -> pricing -> columns -> lower-bound gate | branch tree exploration |
| `BranchingRule` | branch row data、route/arc coefficient、RHS | node queue |
| `BranchAndPrice` | node lifecycle、branch、prune、incumbent、tree status、不可变 NodeRunStats/tree aggregate | pricing internals |
| `PDPTWSolver` | solver orchestration and final Solution assembly、node/tree PAPER_STATS mapping | row 数学 |
| `Solution` | user-facing status、feasibility report、内嵌 ExperimentStatsRow 和固定 schema output | BCP proof logic |
| `Verify` | tiny contracts、independent enumeration、audit probes | production solver behavior |

### 18.5 已关闭的 P0：带 cuts 的 exact certificate 路线

`ColumnGenerationSolver` 的 cut-aware lower-bound gate 已对当前已认证的 SR、additive
robust 和 additive branch rows 解除；NG 仍保持禁止。`dd9e43b` 增加 4-request multi-row oracle：两条 overlapping
SR、4 条 GE/LE robust、vehicle-count 和两层 SET_OUTFLOW 同时活跃，3 个 dual cases
× 7 strategies 全部通过。`BIDIRECTIONAL_FULL` 返回的 negative route set 与 independent
exhaustive enumeration 完全一致；其他 dominance/half-way strategies 只允许省略被支配
路线，但必须保持 exact minimum reduced cost、不能返回 oracle 外路线，并逐路线通过
cost/direct RC audit。

本轮新增的 master/Phase-I 证据已经闭合：

1. tiny full master 在 2 SR + 2 robust + 2 branch rows 下与 7 种 CG strategy 的 objective、
   dual order/sign、model/solved version 对齐；
2. Master 使用严格词典序 Phase-I/II，base/robust/branch 人工量均进入证明；
3. exact/limited base、robust rescue/impossible、branch rescue 分类通过；
4. n=12 with 60 SR cuts/no-NG 从 limited 升级为 root `OPTIMAL`；
5. `6135961` 在现有 `Verify.java` 中加入 `tiny-cut-aware-fractional-5`：21 条 independent
   complete routes、root objective 50/fleet 2.5、1 SR + 1 robust GE activity 分别为 1/2.5；
6. vehicle-down child 的 Phase-I objective、branch artificial mass 均为 0.5，pricing exhaustive
   后生成 `EXHAUSTIVE_PHASE_ONE`；vehicle-up 完整 master/CG objective 均为 60；
7. `CGResult` 在 master dispose 前保存 active SR/robust/branch row snapshots 和 constraint
   count，root/down/up 分别对齐 8/9 constraints、行顺序、sense、RHS、弧系数与 branch 参数；
8. 真实 B&P 当前两个 backend 均为 3 nodes、exact=2、limited=0、infeasible=1、open=0、
   objective/globalLB=60，并通过独立 incumbent route/coverage/fleet/row/objective audit。

因此“构造带 active SR/robust rows 的 fractional child tree”这一 P0 已关闭。`75d3830`
又关闭了无 cuts 条件下真实 `SET_OUTFLOW` selector 和两层 child lifecycle：6-request
双奇环 fixture 的完整路线 LP 先保持 fleet=3 整数、theta 分数，再触发集合出流分支。
`73de363` 把未知 robust row 的 validity/pricing-dual gate 改为 fail closed，`5182a6a` 又将
真实 SR 生命周期升级为默认 cap K3+C5 证书。剩余 P0/P1 不再是重复做一个同构 tiny
fixture，而是把同一证书扩展到更深/多 cut、更广实例和新的 row family validity proof，
并保证所有用于 prune/global LB 的节点都能输出可累计的 exact 证据。

只有 exact route-set oracle、row validity、artificial mass 和 RMP model-version 四项同时
闭合，才可以为某一类 active rows 放宽 gate。放宽必须按 row family 小步提交；不能用
“算例目标值看起来正确”代替节点 lower-bound certificate。

### 18.6 已关闭的 P0：B&P incumbent 和树证书

`944930b fix: validate branch-and-price integer incumbents` 已在现有
`BranchAndPrice.java` 内建立统一的 `validateIntegerIncumbent(node)` 结果。root 和 child
现在只有 validator 通过才能更新 `bestIntegerObjective` 和 `bestIntegerColumns`；此前
`theta > 1` 被当成 binary、路线重复覆盖和成本未复核的生产缺口已关闭。验证包括：

1. solution 长度与 columns 一致，所有 theta 有限且在容差内等于 0 或 1；
2. 被选列不是 artificial，选择路线数不超过 fleet；
3. 每条路线通过 `RouteChecker`，每个 request 被且仅被覆盖一次；
4. 对节点的 vehicle-count、SET_OUTFLOW 及其他已支持 branch rows 聚合 route
   coefficient，按 row sense/RHS 验证；
5. 按路线弧重算 `routeCost_k`，先与 `Column.cost` 对照，再与 node LP objective 在现有
   bound 容差内一致。

回归仍放在 `Verify.java --tiny-bp`，不新增测试文件。现有 preflight contract 已拒绝
`theta > 1`、负 theta、NaN、artificial incumbent、重复/缺失 request、超 fleet、不可行
路线、branch-row 违反和 objective mismatch；随后再执行真实 root-fractional closed-tree
probe。节点只要出现 invalid integer-looking solution，就不能更新 incumbent，也不能据此
关闭树。

`0b5851c fix: preserve incomplete branch-and-price nodes` 已关闭树级第二个 P0。root 或 child
只要 pricing、incumbent validation 或 branching decision 不完整，就会重新放回 open queue；
`BranchAndPriceResult`、`Solution` 和最终文本同时输出 exact/limited/infeasible counters。
当前 n=12 with 60 SR cuts 已报告 `open=0, exact=1, limited=0`，且
`TreeStatus=OPTIMAL`、global lower bound `421.699417814`。`tiny-cut-aware-fractional-5`
则补上 active-row child lifecycle：当前实测 root/down/up 三节点关闭，测试同时允许其他
合法 LP basis 继续产生孙节点，避免把 simplex basis 写成 correctness 条件。后续重点是扩大
多层树与统计覆盖，而不是再次证明同一个三节点形状。

`75d3830 test: certify set-outflow branch-and-price tree` 进一步在现有文件中加入
`tiny-set-outflow-fractional-6`，没有新增测试目录。两个互不混合的三请求奇环各产生 1.5
条 fractional pair routes，因此 root theta 分数但 fleet activity 恰好为 3，生产 selector
必须跳过车辆数分支。完整主问题、CG 和真实树的共同证据为：

```text
complete routes: 30
root: objective=68.099751242242, fleet=3.0, x(delta+(S))=2.5
SET_OUTFLOW <=2: Phase-I=0.5, base artificial=0.5, EXHAUSTIVE_PHASE_ONE
SET_OUTFLOW >=3: objective=73.074813431681, fleet=3.25
Vehicles <=3 below the up child: Phase-I=0.25, branch artificial=0.25
Vehicles >=4 below the up child: integer objective=84.199502484484
tree: OPTIMAL, explored=5, exact=3, limited=0, infeasible=2, open=0
global lower bound=84.199502484484
```

`BranchAndPriceResult` 现在同时保存不可变 `BranchEvent` 快照，记录实际 expanded node 的
type、activity、vertex set 和 floor/ceil RHS。两个 LP backend 都确认第一个事件为
`SET_OUTFLOW(S={1,2,3,4,5,6,7}, 2.5 -> <=2/>=3)`，第二个事件为
`VEHICLE_COUNT(3.25 -> <=3/>=4)`。这关闭了“树数值正确但测试无法证明生产 selector 真走了
SET_OUTFLOW”的假阳性。它仍然只是无 cuts 的代表性两层证书，不能外推为任意活动行下的
普遍 BCP 完整性。

### 18.7 Dynamic half-way 专项审计

`10873c6 test: certify dynamic half-way final merge` 已关闭该 correctness 审计。生产循环的
关键不变量为：`H_F` 只会下降，`H_B` 只会上升。若 forward label 在某次 poll 时因边界
停止，则

```text
t_f > H_F(at stop) >= H_F(final) >= H
```

因此它仍满足论文 forward merge candidate 的 `end depot or t_f > H` 条件。backward label
停止时相应有 `t_b <= H_B(at stop) <= H_B(final) <= H`，而 `finishPricing` 会在同一节点
检查全部仍有效的 backward labels。最终选择
`H=(H_F(final)+H_B(final))/2` 不会丢失历史 boundary pair。被 dominance 退休的 label 仍由
主论文 Proposition 2 的替代路径论证覆盖。

专项 fixture `tiny-dynamic-final-merge-2` 只产生三条完整路线：

```text
[0,1,2,5]       cost=4, RC=+0.1
[0,3,4,5]       cost=8, RC=+3.8
[0,1,2,3,4,5]   cost=8, RC=-0.1
```

request dual 为 `(3.9, 4.2)`，所以第三条是唯一负列。FULL、FORWARD_ONLY、BACKWARD_ONLY、
DYNAMIC-SS 和 DYNAMIC-SW 都必须穷尽、无 limit、只返回第三条路线，并逐路线通过 independent
cost/direct-RC audit。两个 dynamic 策略最终均为 `H_F=H_B=H=15`；目标路线最后 delivery
服务时间为 16，但 `maxForwardExpandedTime=10`，故该 delivery label 不可能被 forward
扩展到 end depot。目标路线此前所有 forward prefix 时间都不大于 15，所以唯一可能的
非 depot forward candidate 就是时间 16 的 boundary label；测试同时观察到双侧 boundary
labels、forward merge candidates、merge pairs、双向选择、tie 和 bound updates。

这证明当前 final midpoint merge 的小规模完整性，不等于复现 Tilk et al. 的完整实验统计。
当前 immediate dominance 与论文批量处理的 workload 口径仍不同；后续优化 dynamic queue
或 inactive-label 清理时必须保留此 oracle，不能只比较标签数量。

### 18.8 SR tailored dominance

`ede25ad feat: add tailored subset-row dominance` 已在原有 `Label`、pricing solver、
`SolverConfig` 和 `Verify` 中完成该项，没有新增生产类或测试目录。论文依据是 Jepsen et al.
(2008) pp.502-504 Propositions 4-6，以及目标论文 pp.525-526 对 `l=2` parity resource 的专门化。

对 cut `q` 定义：

```text
eta_q(L) = floorMod(srVisits_q(L), l_q)
Q(L1,L2) = {q | sigma_q < 0 and eta_q(L1) > eta_q(L2)}
```

除原 strong/weak、time、load、completed/open 和 NG guard 外，tailored cost 条件为：

```text
reducedCost(L1) - sum_{q in Q(L1,L2)} sigma_q <= reducedCost(L2)
```

这里 `sigma_q<=0`，所以每个 `-sigma_q` 是候选支配标签未来可能比另一标签多支付一次的
最坏 penalty。`Label.reducedCost` 已包含过去每次跨过 `floor(visits/l)` 边界时的 penalty；
dominance 只比较 residue，但 `srVisits` 仍保存完整计数。merge 继续使用完整计数，因为：

```text
-sigma*(floor(f/l)+floor(b/l))
+sigma*(floor(f/l)+floor(b/l)-floor((f+b-openAcrossMerge)/l))
= -sigma*floor((f+b-openAcrossMerge)/l)
```

模式与保护：

- `pdp.pricing.srDominance=TAILORED|CONSERVATIVE`；elementary 默认 `TAILORED`。
- NG/non-elementary 自动使用实际模式 `CONSERVATIVE`，`PricingStats` 记录实际模式。
- 若数值上出现不合法的正 `sigma`，对应资源回退 raw-count equality；零 dual 可忽略 residue。
- 原 `dominates(other, mode)` API 仍是 conservative，避免无 cut 上下文的调用误用 tailored。

验证证据：

1. direct dominance contract 覆盖单 cut penalty equality/epsilon-fail、多个 cut penalty 累加、
   forward/backward、raw count `0/2` 同 residue、strong/weak open subset、零 dual、正 dual
   fail-closed、NG state equality 和 NG solver fallback；
2. 两条 overlapping SR、4 条 robust GE/LE、vehicle-count 和两层 SET_OUTFLOW 同时活跃；
3. 3 dual cases × 7 strategies × 2 SR modes，CPLEX 与 fallback 全部 exhaustive、0 audit mismatch；
4. FULL 在两种模式都与 independent exhaustive negative route set 完全一致；其他策略的
   tailored route set 是 conservative 子集，没有额外路线，exact minimum direct RC 相同；
5. tailored 共删除 17 条被支配负路线，累计 dominated labels 从 102 增至 213，21 个
   strategy/case 比较全部观察到支配增益；
6. n=12 `AA30_12.ll --bp --nong --pricing=dynamic`：60 SR cuts、8 次 CG、635 columns、
   root `OPTIMAL`、open=0、目标 `421.699417814`、2 vehicles。

仍不能声称 NG 下 tailored dominance 已证明，也不能把 tiny 标签下降比例外推到论文 workload
表。当前累计统计已经输出实际生效的 SR mode、labels dominated/rejected/retired、merge pairs
和方向/merge pricing time；下一步应使用同一 schema 复现论文策略 workload 表，而不是继续
增加另一套临时日志。

### 18.9 论文风格统计

`2e26fda feat: accumulate paper-style pricing statistics` 和
`3fb6bc8 feat: expose branch-and-price experiment statistics` 已关闭“统计只有零散打印、
无法比较 strategy/node/tree”的工程缺口。它们不是论文全量 workload 表：当前只保证统计
口径可重复、可验证、可由脚本读取；论文的全实例批量实验仍是后续工作。

#### 18.9.1 数据流和唯一写入点

统计只能沿现有 result object 传递，不能在 `Main`、shell 脚本或第二套日志类中重新推断：

```text
BidirectionalLabelingSolver.PricingResult / PricingStats
    -> ColumnGenerationSolver.MutablePricingAggregate
    -> ColumnGenerationSolver.PricingAggregate (immutable)
    -> CGResult
    -> BranchAndPrice.NodeRunStats (one actual CG node)
    -> BranchAndPriceResult.tree PricingAggregate (sum of node aggregates)
    -> Solution.ExperimentStatsRow
    -> Solution.toString() / existing .solution.txt output
```

唯一的累计点如下：

| 层级 | 源码位置 | 写入时机 | 绝不能改成 |
|---|---|---|---|
| 单次 pricing | `ColumnGenerationSolver.solve()` | `solvePricing()` 返回后立即记录 | 从 console 文本解析 labels/routes |
| 插列 | `ColumnGenerationSolver.solve()` | route 去重和 `addExistingColumn` 后记录 inserted/duplicate | 使用最终 column pool 代替 generated columns |
| cut separation | `ColumnGenerationSolver.solve()` | SR、RCI、2PATH row 实际成功加入后 | 用 active row 数倒推本次新增数 |
| CG snapshot | `CGResult` 构造时 | master dispose 前，复制 active rows 和 aggregate | 保存可变 `CutManager` 引用 |
| B&P node | `BranchAndPrice.processNode()` | `cgSolver.solve()` 返回的紧后一行，所有 return 前 | 只记录 PROVEN node，漏掉 Phase-I infeasible/incomplete node |
| B&P tree | `PricingAggregate.plus()` | 对每个实际运行 CG 的 node 求和 | 用 `totalColumns`、incumbent 列或最后一个 CG 代替树累计 |
| 输出 | `PDPTWSolver` -> `Solution.ExperimentStatsRow` | LP: node+tree；B&P: every CG node+tree | 新建平行 CSV writer 或修改 `Main` |

`BranchAndPrice` 的 pre-bound prune node 没有运行 CG，也没有 `NodeRunStats`；不能为了让
行数等于已创建节点数而伪造零统计。`exploredNodes` 在当前实现的语义正好是实际
`processNode()` 调用数，因此 tiny verifier 要求 `nodeRuns.size()==exploredNodes`。

#### 18.9.2 `PricingAggregate` 的不可混用口径

`ColumnGenerationSolver.PricingAggregate` 是不可变值对象。`plus()` 对次数、labels、时间、
routes、columns 和新增 rows 做加法；对 strategy/dominance mode 使用相同值或 `MIXED`；
对 `ngEffective/cutsEnabled` 使用 OR；对 active SR/robust row 数使用 max。后两类不是累计
计数，不能把它们再相加。

| 字段组 | 精确定义 | 常见错误 |
|---|---|---|
| `pricingCalls` | 每次实际调用 pricing 的次数 | 等同 CG iterations；cut-only iteration 不调用 pricing |
| `phaseOneCalls/phaseTwoCalls` | pricing 运行时所在的 master Phase-I/II | 用最终 phase 覆盖全部历史 |
| `exhaustiveCalls/limitedCalls` | `PricingResult.isExhaustive()` 的逐调用累计 | 以 B&P final TreeStatus 推断 |
| primary/triggered termination buckets | primary 每次恰一项；triggered 可有多个 limit | 将多个 triggered limit 误当成多次 pricing |
| `negativeRoutesFound` | return cap 截断前的负路线数 | 与 `routesReturned` 或 inserted columns 混同 |
| `routesReturned` | pricing 返回给 CG 的负路线数 | 假定全部都能插入；可能 duplicate |
| `generatedColumns` | 实际插入的、此前不存在的 pricing column 数 | `columns.size()`；后者含初始/人工/parent warm start |
| `duplicateColumns` | returned route 因已存在而未插入的次数 | tree 中不同 node 的同序列路线去重为全局一次 |
| labels dominated | dominance 事件累计 | 最终 inactive label 数 |
| SR/RCI/2PATH rows added | 本 CG solve 中 separation 实际加入的数 | 当前 active row 数 |
| active SR/robust rows | CG 结束时实际活动 rows；tree 为 node peak | tree node 数量乘以 rows |

单次和累计均由 `Verify.pricingAggregateViolation(...)` 检查下列不变量：

```text
pricingCalls = phaseOneCalls + phaseTwoCalls
pricingCalls = exhaustiveCalls + limitedCalls
pricingCalls = sum(primary termination buckets)
primary[COMPLETE] = exhaustiveCalls
routesReturned <= negativeRoutesFound
generatedColumns + duplicateColumns <= routesReturned
created(direction) = accepted(direction) + rejected(direction)
dominated(direction) = rejected(direction) + retired(direction)
retired(direction) <= accepted(direction)
processed(direction) + inactiveSkipped(direction) <= accepted(direction)
```

在 clean tiny exact runs 中还会检查
`generatedColumns + duplicateColumns == routesReturned`。对 audit mismatch 早退的生产路径
不能写成全局等式，因为记录 pricing 后会在进入插列前中止。

#### 18.9.3 node/tree 快照和 proof 语义

`BranchAndPrice.NodeRunStats` 保存 node id、parent id、depth、branch-row 数、CG status、
iterations、model/solved version、RMP objective、certified lower bound、三类人工质量、
active row family、final pricing 状态和不可变 aggregate。它在 `processNode()` 的唯一汇合点
创建，所以以下 node 都必须被输出：

1. 已认证的 `LP_OPTIMAL` node；
2. `EXHAUSTIVE_PHASE_ONE` 证明的不可行 node；
3. 有 current RMP solution 但 pricing limited、人工变量残留或 lower bound 未证明的 node；
4. 无 current RMP solution 的 numerical/incomplete node。

tree 结果要求：

```text
sum(node.iterations) = BranchAndPriceResult.cgIterations
max(node.columnPoolSize) = BranchAndPriceResult.peakColumnPool
sum(node.PricingAggregate) = tree PricingAggregate
last(node.rmpObjective) = BranchAndPriceResult.currentRmpObjective
```

`peakColumnPool` 保留了旧 `getTotalColumns()` 的兼容语义，但文档和新 schema 不再把它叫
“total generated columns”。`cumulativeInsertedColumns` 应读取 tree aggregate 的
`generatedColumns`；在不同 branch node 中同一路线重新生成是允许的，因此它可以明显大于
peak pool，也不等于最终 incumbent 路线数。

`pricingTermination` 与 node `exhaustive` 只在 CG 的最终 RMP solution 当前有效时输出。
若 cut-only iteration 改变了 model version 而尚未重解，旧 pricing call 已不代表最终模型，
这两个字段必须为 `NA`。tree 的 `pricingTermination=NA`，tree `exhaustive` 表示“全部
pricing calls 是否 exhaustive”，不是“最终 tree 有没有 optimality proof”。因此 n=12/n=14
可以是 `TreeStatus=OPTIMAL` 而 `exhaustive=false`：早期 route-return cap 曾发生，但后续
complete pricing 在最终模型上给出了允许 root closure 的 certificate。

`incumbentObjective` 也不能无条件写入。LP-only heuristic 只有经过路线可行、唯一覆盖和
fleet 检查后才能写数值；CG limited 时可能只得到部分 tours，此时字段必须为 `NA`。这项在
`tiny-wide-3-limited-stats` 回归中显式验证。

#### 18.9.4 `PAPER_STATS` 固定 schema

`Solution.toString()` 在 routes 之前追加每行：

```text
PAPER_STATS,schemaVersion=1,scope=node|tree,...
```

它同时出现在 console 和既有 solution 文本文件中，不需要改 `Main.java`。所有数值使用
`Locale.ROOT`，未知值只写 `NA`；包含逗号的 value 会把整个 `key=value` 作为 CSV field
转义；termination buckets 使用 `|`，例如
`COMPLETE=6|ROUTE_RETURN_LIMIT=1`，不在 value 内引入逗号。

schema 固定为 64 个 key，顺序不可变。脚本不应依赖人类摘要行：

| key 组 | 固定 key |
|---|---|
| identity | `schemaVersion,scope,instance,nodeId,depth` |
| configuration | `strategy,forwardDominance,backwardDominance,srDominance,cutsEnabled,ngEffective` |
| solve state | `treeStatus,nodeStatus,cgStatus,cgIterations` |
| pricing calls | `pricingCalls,phaseOneCalls,phaseTwoCalls,exhaustiveCalls,limitedCalls,pricingTermination,primaryTerminationCounts,triggeredLimitCounts,exhaustive` |
| columns/routes | `generatedColumns,duplicateColumns,peakColumnPool,negativeRoutes,routesReturned` |
| labels | `labelsCreated,forwardLabelsCreated,backwardLabelsCreated,labelsProcessed,forwardLabelsProcessed,backwardLabelsProcessed,labelsDominated,forwardLabelsDominated,backwardLabelsDominated,labelsRejected,labelsRetired,inactiveLabelsSkipped` |
| merge/time | `mergePairsChecked,forwardTimeMs,backwardTimeMs,mergeTimeMs,pricingTimeMs,elapsedSeconds` |
| cuts | `srRowsAdded,robustRowsAdded,rciRowsAdded,twoPathRowsAdded,activeSrRows,activeRobustRows,activeRciRows,activeTwoPathRows,activeOtherRobustRows,activeBranchRows` |
| proof/objective | `maxBaseArtificialMass,maxRobustArtificialMass,maxBranchArtificialMass,maxArtificialMass,rmpObjective,incumbentObjective,lowerBound` |

heuristic 行是独立 schema，不占用或重解释上述 64 个 key：

```text
PAPER_HEURISTIC_STATS,schemaVersion=2,scope=node|tree,...
```

它固定为 39 个 key；相对旧 v1/36-key，在 `arcLimit` 后新增
`forwardDominance,backwardDominance,srDominance`，用于证明实际运行的 heuristic dominance，
而不是只依赖 `SOLVER_CONFIG` 推断。无 heuristic calls 时三个字段必须为 `NONE`；paper profile
有 calls 时应为 `HEURISTIC_IGNORE_OPEN,HEURISTIC_IGNORE_OPEN,TAILORED`（若 NG 有效，SR mode
仍按实际 conservative fallback 记录）。任何后续字段变化必须升新 version，不能静默改变 v2。

LP-only 总是有两行：`nodeId=0,depth=0,nodeStatus=LP_ONLY`，随后是 nodeId/depth 为 `NA` 的
tree 行。B&P 先按实际 CG node 的处理顺序输出 node 行，最后一行才是 tree。tree 中
`max*ArtificialMass` 和 active row family 是 node peak；row-added 和 aggregate counters 是
tree sum。`maxArtificialMass` 是单个 node 的三类人工质量之和的最大值，不能把三类各自峰值
来自不同 node 后再相加。

#### 18.9.5 当前验证证据

`Verify` 没有新增测试目录，现有入口已增加：

1. tiny CG certificate 与 active-row certificate 检查 aggregate 关系、strategy、NG、active
   SR/robust rows；
2. Phase-I exact/infeasible child helpers 同样调用 aggregate invariant；
3. 四类 tiny B&P tree 检查 node aggregate 求和、iteration sum、peak pool、last RMP、
   Phase-I/II 覆盖及 preloaded active rows；
4. `checkPaperStatsOutputContract` 检查两行 LP output、64-key 顺序、`NA`、`Locale.ROOT`、
   quoted instance、渲染进 `Solution.toString()`，并验证 incomplete heuristic 的
   `incumbentObjective=NA`；
5. root-fractional B&P probe 检查每个 node row 与 `NodeRunStats` aggregate 相同，最后 tree
   row 与 `BranchAndPriceResult` aggregate 相同。
6. ignore-open A/B 在同一全弧和 pricing context 下比较 exact dominance 与 heuristic
   dominance：labels created `208->157`，ignore-open dominated=70；随后 unrestricted exact
   min RC=-3 与完整 oracle 一致。
7. heuristic node/tree schema 检查 v2/39-key、actual dominance 的 `NONE`/paper-mode 边界和
   `PricingAggregate.plus()` 的 mode 合并；exact `PAPER_STATS v1` 仍固定64-key。

已通过的命令必须保持为 PowerShell 工作流：

```powershell
Set-Location G:\optbp\PDPTW20260528\PDPTW20260528
$cplexJar = 'D:\Application_install\Cplex\cplex\lib\cplex.jar'
$env:Path = 'D:\Application_install\Cplex\cplex\bin\x64_win64;' + $env:Path
$sources = @(Get-ChildItem src\main\java -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -cp $cplexJar -d target\classes $sources
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-oracle
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-bp
java -cp 'target\classes' pdp.Verify --tiny-oracle
java -cp 'target\classes' pdp.Verify --tiny-bp
java -cp "target\classes;$cplexJar" pdp.Main `
    .\PDPTW_instances\RC\AA30_12.ll --paper-exact --nodes=1 --time=120
```

不要把 n=12/n=14 的 `PAPER_STATS` 时间直接写进论文对比表：它们依赖本机、JVM 和当前
small-instance 配置。可比较的是同一次、同 backend、同参数下的 strategy 相对 labels、
merge pairs、calls 和 columns；正式表必须保存完整命令、commit、backend 和 schemaVersion。

#### 18.9.6 下一位 Agent 的统计扩展卡

若论文表需要的新统计字段，按以下顺序操作，禁止从输出文本回填：

1. 先在 `PricingStats` 或已有 master/branch result 中确认原始事件的唯一发生点；
2. 仅在 `MutablePricingAggregate` 增加累计字段、`recordPricing/recordColumns` 或既有
   row-separation 点记录；增加对应 immutable getter 和 `plus()`；
3. 把字段加入 `samePricingAggregate`、`pricingAggregateViolation` 或 tree invariant；
4. 在 `NodeRunStats` 补充 node-local 快照；tree 的 sum/max 规则必须显式写出；
5. 先判断字段属于 exact 还是 heuristic。`PAPER_STATS v1/64-key` 和
   `PAPER_HEURISTIC_STATS v2/39-key` 都已冻结；任何一侧新增字段都必须升对应的新 version，
   不能静默改变现有 key 顺序或含义；
6. 用 tiny oracle/B&P 先验证，再只跑一个 n=12 和一个 n=14；
7. 代码与 README 分开显式暂存、分开提交。

仍未完成的实验工作不是再造日志，而是：固定论文实例/strategy/configuration matrix，逐格运行，
保存 schemaVersion、commit、backend、wall-clock 环境，验证 `exact/limited` 口径后再生成
论文可比汇总。不得把 route-return-cap 的早期 limited call 从统计中删除，也不得把
`TreeStatus=OPTIMAL` 错写成“每一次 pricing 都 exhaustive”。

### 18.10 小步 Git 节奏

每个提交只闭合一个可复核合同，建议顺序：

```text
docs: add authoritative reproduction continuation guide
fix: validate branch-and-price integer incumbents
test: expand mixed-row exact pricing oracle
fix: preserve incomplete branch-and-price nodes
test: certify set-outflow branch-and-price tree
test: certify dynamic half-way final merge
feat: add tailored subset-row dominance
docs: close tailored subset-row reproduction gap
feat: accumulate paper-style pricing statistics
feat: expose branch-and-price experiment statistics
docs: close paper-style experiment statistics gap
fix: preserve duration-feasible backward suffixes
feat: add arc-reduced pricing fallback
feat: enable auditable two-level paper pricing
feat: add paper ignore-open pricing heuristic
docs: close paper ignore-open reproduction gap
feat: add RC-family branch-before-cuts scheduling
feat: reproduce randomized two-path separation
```

每轮只显式暂存本轮文件，禁止 `git add .`。提交前使用 PowerShell 执行：

```powershell
git diff --check
git status --short --branch
$cplexJar = 'D:\Application_install\Cplex\cplex\lib\cplex.jar'
$sources = @(Get-ChildItem src\main\java -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -cp $cplexJar -d target\classes $sources
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-oracle
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-bp
java -cp 'target\classes' pdp.Verify --tiny-oracle
java -cp 'target\classes' pdp.Verify --tiny-bp
```

高风险改动再补 n=12 和 n=14 的 no-cuts/no-NG dynamic B&P；cut-aware 改动补 n=12
with-cuts，并按实时证书决定 `OPTIMAL` 或 `PRICING_LIMITED`。PDF、`paper_required`、
`reference`、`lib`、`milp`、`.agent` 不得暂存；不做未经批准的批量删除。

### 18.11 完成判据

“完整复现”要求同时满足：

1. 七种 pricing strategy 在代表性 fixed-dual elementary oracle 上得到相同 exact 最小 RC，
   并覆盖 static/dynamic half-way、SS/SW dominance、merge 和最大路线时长；
2. SR、robust、branch rows 的 coefficient、sense、dual sign、DTI/PTI repair、merge
   correction 和 Phase-I 状态均有独立合同；
3. 所有用于 prune 或 global lower bound 的 B&P nodes 都有 exact certificate；
4. incumbent 经过 binary theta、真实路线、唯一覆盖、fleet、branch rows 和 objective 复核；
5. root-fractional 小树与至少一个带 cuts 的 child tree 能真实关闭，limited node 不被隐藏；
6. n=12、n=14、n=16 代表性实例稳定，并能输出 node/tree、strategy、cut-family、termination、
   labels、merge、columns 和人工质量的固定 `PAPER_STATS v1`，并单独输出 actual dominance、
   arc mask 和 heuristic workload 的 `PAPER_HEURISTIC_STATS v2`；但这不等于论文全量
   workload 表已复现；
7. README 的差距、证据和限制与当前 HEAD 同步。

当前第 1、2、4、5、7 项已有较强代表性证据；SR tailored dominance、backward suffix
arrival-function、RC-family Stage A/Stage B、显式 `>=` DFS priority 和随机化 2-path 已在
elementary paper profile 中闭合。第 3 项已在四类 tiny tree（含真实 SR separation/child
inheritance 与 `SET_OUTFLOW -> vehicle-count` 两层树）和 root-integral n=12/n=14/n=16 上成立，
但不外推为任意规模树证明。RC+ 内存派生、显式 `RC_PLUS_REVERSE` 文件上的同一放宽、实际
派生配置输出和 duration provenance 已由 `ec78cda`、`6f1a794`、`fd1159e`、`d5ad291` 闭合。
按“程序机制复现，不计全量 benchmark”的当前口径，已无论文和已提供原文能够唯一确定、但
源码仍未实现的已知机制。reverse generator 因未公开 demand permutation/seed 不属于目标；
未来新增 row family 仍必须单独证明 validity 与 pricing-dual capability。

### 18.12 当前权威交接：程序级复现（2026-07-24）

本节是下一位 Agent 的**当前权威入口**。前面的章节保留了项目演进、反例和历史实现卡，
其中出现的旧 commit 状态只能作为背景；若与本节冲突，以本节、当前源码和实时回归为准。

#### 18.12.1 当前完成目标与非目标

当前目标是复现论文算法对应的程序行为，不要求复现论文 Table 2/Table 3 的全量 benchmark
数值。验收只使用 tiny 内存合同和 1-2 个代表算例。以下内容不计入当前完成百分比：

1. 220 个实例的全量批跑结果；
2. 原机器上的绝对运行时间和论文表格中的平均时间；
3. same-dual 六策略回放 runner；
4. reverse 数据集中未公开的随机 demand permutation；
5. 未经论文或本地实例文件给出的实例名单推断。

程序仍必须满足 exact correctness：任何用于 lower bound、prune、infeasibility 或 integer
optimality 的节点都必须有当前 model version 下的 exhaustive exact pricing 证书。heuristic
pricing、随机 cut separation 和状态限额可以少找到列或 cut，但不能生成无效证明。

#### 18.12.2 仓库与协作边界

- 工作目录：`G:\optbp\PDPTW20260528\PDPTW20260528`。
- 当前分支：`codex/pdptw-paper-reproduction`。
- 只能使用 PowerShell 工作流。
- 不读取或修改 `Pattern`、`reference`。
- 不批量删除文件；若确有需要，必须先取得用户审批。
- 不新增平行 source tree、runner tree 或测试目录；优先扩展现有 Java 类和 `Verify.java`。
- 不暂存 `.agent/`、PDF、`paper_required/`、`reference/`、`lib/`、`milp/`。
- 每个提交只关闭一个可证伪合同，显式列出 `git add -- <files>`，禁止 `git add .`。

最近的关键提交：

```text
71f9c32 feat: reproduce randomized two-path separation
a39046e feat: prioritize up branches in depth-first search
b2e9e79 feat: schedule RC cuts after vehicle branching
079daa4 feat: model RC vehicle fixed cost
6444514 feat: add explicit paper instance groups
2c81c19 refactor: separate cut rows from separation control
631b8b7 feat: add paper ignore-open pricing heuristic
```

#### 18.12.3 现有目录内的职责划分

| 位置 | 唯一职责 | 后续修改约束 |
|---|---|---|
| `pdp/Main.java` | CLI、文件入口、paper group 选择、solution 写出 | 不创建第二个 experiment runner；实例变换只调用数据/配置层的已有方法 |
| `pdp/SolverConfig.java` | profile 默认值、paper group、结构化配置行 | 所有随机/限额/派生选择必须进入 `SOLVER_CONFIG` |
| `pdp/data/PDPTWInstance.java` | 不可变实例、节点编号、travel/arc 预计算 | RC+ 等派生返回新实例；禁止原地改 Node/Request |
| `pdp/solver/PDPTWSolver.java` | 顶层 LP/B&P 流程和 Solution 汇总 | 不复制 pricing/master/branch 实现 |
| `pdp/colgen/ColumnGenerationSolver.java` | Phase-I/II、RMP/定价循环、cut separation gate | heuristic 永远不能签发 exact 证书 |
| `pdp/colgen/MasterProblem.java` | request/fleet/SR/robust/branch rows 和 dual | row 顺序、sense、人工变量类型必须与 pricing 快照一致 |
| `pdp/labeling/BidirectionalLabelingSolver.java` | 七种 pricing strategy、half-way、merge | exact route set/min RC 是首要不变量 |
| `pdp/labeling/ResourceExtensionFunction.java` | forward/backward REF、DTI/PTI repair | 新 row dual 必须先证明 additive pricing 表示 |
| `pdp/cuts/CutManager.java` | SR、RCI、2-path separation 与 row 生命周期 | 随机噪声只改变 candidate growth，不改变真实 flow/row 数学定义 |
| `pdp/branching/BranchAndPrice.java` | node 调度、两阶段 RC 流程、分支、树证书 | limited/artificial node 保持 open；禁止伪 prune |
| `pdp/Verify.java` | 所有内存 oracle、合同和代表性 probe | 不新建碎片化测试文件；失败必须能定位到论文不变量 |

#### 18.12.4 当前 paper exact 执行路径

当前 HEAD 的完整单节点流程如下：

```text
load instance
  -> apply paper group: RC+ due/capacity derivation + vehicle fixed cost
  -> build initial real + artificial columns
  -> heuristic arc-reduced pricing (ignore-open dominance)
  -> unrestricted exact pricing on the same solved model version
  -> RC-family Stage A: inherited rows only, no new separation
       -> fractional fleet: vehicle branch immediately
       -> integer fleet: Stage B, RCI -> randomized 2-path -> SR
  -> non-RC-family: RCI -> randomized 2-path -> SR in normal CG
  -> branch priority: vehicle count, then SET_OUTFLOW
  -> depth-first queue: >= child has explicit higher priority
  -> incumbent validator + exact tree-status/global-LB audit
```

heuristic pass 找不到列、只找到重复列或达到任意 heuristic 限额时，必须在相同 model version
立即运行 unrestricted exact pass。只有 exact pass 的 `COMPLETE`、`exhaustive=true`、
`pricingContextVersion==solvedVersion` 才能关闭当前 RMP。

#### 18.12.5 已关闭的论文程序机制

1. forward/backward/full/static/dynamic 七种定价策略和 SS/SW dominance；
2. static/dynamic half-way boundary、非仓库最终 merge 和 exact route replay；
3. backward suffix arrival function 与最大路线时长 dominance；
4. elementary SR(l=2, |U|=3)、tailored SR dominance 和 n>40 separation；
5. RCI/2-path directed robust rows、GE/LE dual sign、DTI/PTI repair；
6. randomized 2-path：all customer starts、5 trials、paper noiseMax=0.3、严格 `<2`/`>3`、
   ordered exact feasibility、complete/incomplete cache 和 fail-closed state cap；
7. 词典序 Phase-I/II、base/robust/branch 三类人工变量；
8. vehicle-count 与 SET_OUTFLOW branching、RC Stage A/Stage B、显式 `>=` DFS priority；
9. integer incumbent 对 binary theta、路线、覆盖、fleet、branch rows 和 objective 的复核；
10. node/tree `PAPER_STATS v1` 和 heuristic `PAPER_HEURISTIC_STATS v2` 聚合合同；
11. RC/RC+ 每条非空路线固定车辆成本 10000；
12. paper profile 的 elementary、NG off、Bi-Dy-SS、arc-reduced/ignore-open/exact 配置；
13. RC+ 不可变派生：所有节点 due `+25`、capacity `+10`、depot-horizon duration provenance、
    travel/feasible-arc 重建、七组 paper mapping 和实际 `SOLVER_CONFIG` 派生标记。

#### 18.12.6 当前完成边界

RC+ 已在现有不可变实例结构内完成：派生副本保留 id、request mapping、坐标、ready time、
service、load、车辆数和固定车辆成本，对所有 depot/pickup/delivery 的 due 增加25、容量增加10，
并重建 travel/feasible-arc 数据。文件 loader 通过命名 factory 记录 max-route-duration 来自 start
depot horizon；手工构造实例的独立 duration 即使数值碰巧等于 depot horizon 也不会被误改。

reverse 不是一个可凭空完整重建的确定性程序步骤。论文除交换 pickup/delivery、使用
`[b_end-b_i, b_end-a_i]` 时间窗外，还随机置换 request demands，但未公布 permutation/seed。
因此当前程序只应读取明确给出的 reverse 实例文件；不得自行选择随机 seed 后宣称生成了论文
原 reverse 数据集。`RC_PLUS_REVERSE` 可在一个明确的 RC reverse 文件上应用 RC+ 的 due/capacity
放宽，因为该放宽与论文 reverse 时间窗公式的右端变化一致。

最终审计已确认 paper group、派生标记、固定成本、solver 控制台和 solution 首行一致。
`reverseGroup=true` 只表示外部输入的 paper group 声明，不表示程序生成或验证了官方 reverse
数据。源码中不存在 RC+ 相关 TODO/FIXME；历史章节里的实验表和更大树覆盖只作为可选证据或
未来优化，不参与当前程序机制完成度。

#### 18.12.7 RC+ 完成证书

1. `SolverConfig.PaperInstanceGroup.usesRcPlusRelaxation()` 仅对 `RC_PLUS`、
   `RC_PLUS_REVERSE` 返回 true；
2. `PDPTWInstance.withRcPlusData()` 幂等并返回深拷贝节点/请求的派生实例；
3. `createWithDepotHorizonDuration()` 显式保存 duration 来源，公共构造器保持独立 duration；
4. `Main.applyPaperInstanceGroup()` 集中应用 RC+ 放宽和车辆固定成本；
5. `SOLVER_CONFIG` 输出 actual `rcPlusDerived`、due/capacity extension 和 `reverseGroup`；
6. `Verify` 覆盖 source immutability、所有节点/Request 配对、travel matrix、可行弧单调性、
   fixed-cost 交换律、全部七组 mapping 和配置行；
7. CPLEX/fallback tiny oracle 各420次定价零失败，双 backend tiny B&P 通过；
8. 显式 `--paper-group=RC_PLUS` 的 `AA30_12.ll`：capacity=25、`rcPlusDerived=true`、
   `OPTIMAL`、objective/global LB=`10405.337937053`。

#### 18.12.8 每次提交的最小验证矩阵

```powershell
Set-Location G:\optbp\PDPTW20260528\PDPTW20260528
$cplexJar = 'D:\Application_install\Cplex\cplex\lib\cplex.jar'
$env:Path = 'D:\Application_install\Cplex\cplex\bin\x64_win64;' + $env:Path
$sources = @(Get-ChildItem src\main\java -Recurse -Filter '*.java' |
    ForEach-Object { $_.FullName })
& javac -encoding UTF-8 -cp $cplexJar -d target\classes $sources
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-oracle
java -cp "target\classes;$cplexJar" pdp.Verify --tiny-bp
java -cp 'target\classes' pdp.Verify --tiny-oracle
java -cp 'target\classes' pdp.Verify --tiny-bp
```

实例派生或 objective 改动再补一个 n=12。验证 RC+ 时必须显式使用
`--paper-exact --paper-group=RC_PLUS`，不能依赖 AA 文件名推断（AA 默认只推断为 `RC`），并检查
solution 首行的 `rcPlusDerived=true`。只有当改动会影响规模行为时才补一个 n=14。
不得以目标值相等替代 modelVersion、artificial mass、exhaustive pricing、tree status 和 route
feasibility 证书。

#### 18.12.9 下一位 Agent 开工前检查单

1. `git status --short --branch`，确认只处理本轮 tracked 文件；
2. 阅读本节和目标方法附近源码，不从历史 TODO 直接推断当前缺口；
3. 写明本轮关闭的论文条款、exact/heuristic 边界和反例；
4. 修改前确认不需要新文件；若现有类可承载，禁止新增；
5. 先加/扩展 `Verify` 合同，再做生产路径接线；
6. 运行双 backend tiny suite；高风险时只加一个代表算例；
7. `git diff --check` 后显式暂存并做单一主题提交；
8. 更新本节的完成状态和最后的 Codenote 优化项。

## 19. Codenote/优化空间（文档最终章节）

当前 tracked 工作树没有独立 Codenote 文件；这里把现有源码注释、诊断入口和论文实验
口径中可继续优化的部分统一记录。所有优化都必须排在 correctness certificate 之后：

1. 持久化 RMP，减少每个 CG iteration 和 child node 的重复建模，同时保持 row order、
   `modelVersion/solvedVersion` 和 dual extraction 不变；
2. 为 robust/branch route coefficient 建立带 row-version 的缓存，避免重复扫描路线；
3. 为 dynamic queues 使用 active counter 和惰性删除，先以 boundary oracle 保证结果等价；
4. 按 current vertex、completed/open masks、time/load 窗口索引 merge candidates，但不能
   丢弃任何论文条件下可能兼容的 label pair；
5. 将 2-path/RCI candidate filtering 和紧凑 state key 作为独立性能提交，保持 directed
   arc semantics；
6. SR tailored dominance 已默认用于 elementary；后续优化必须保持 exact minimum RC、FULL
   oracle route set、无 extra route 和 NG conservative fallback，并用累计统计评估收益；
7. 以结构化单行统计做 profiling，同实例、同 dual、同策略比较修改前后的 labels、merge、
   columns 和时间；任何性能提交必须保存修改前后同 schemaVersion 的行；
8. `CGResult` 的 active-row snapshot 必须在 native master dispose 前生成；未来若启用持久
   CPLEX 模型，禁止测试或上层代码读取已释放的 `MasterProblem`。
9. 当前 B&P 串行节点共享 `CutManager`，row 的 sigma/omega 会被后求解节点覆盖；若未来并行
   节点，应使用 node-local dual snapshot 或不可变 row signature，不能共享可变 dual 状态。
10. 多层树统计应按 node id/depth/row family 聚合，而不是只保存最后一个 RMP；这既支持
    论文表格，也能发现某一 child 独有的 label/merge 爆炸。
11. n=12/n=14 都观察到一次 `ROUTE_RETURN_LIMIT`，随后 complete pricing 才关闭 root；可研究
    自适应 returned-route cap 或按 reduced cost 分层返回，但 cap 只能影响列批量，不能把
    limited call 伪装成 exact call，也不能跳过最终 complete pricing。
12. n=14 当前约 16595 labels created、23041 merge pairs；优先用现有字段比较 merge bucket
    索引、required-open key 和 time/load window 的收益。优化必须保持 FULL negative route
    set、所有 strategy exact minimum RC 和 dynamic final-boundary certificate。
13. n=12/n=14 均一次加入 60 个 SR rows，说明 separation batch、row aging 和 inactive-row
    管理可能比继续微调单个 dominance 比较更有收益。任何 row 删除/aging 都必须同步
    model version、dual layout、label resource dimension 和 tree exact gate，不能只从
    `CutManager` 列表删除对象。
14. labels retired 与 inactive skipped 已可观察；可以研究 queue 中 inactive label 的压缩、
    bucket active-count 和对象池，但不可复用仍被 path reconstruction、merge candidate 或
    dominance bucket 引用的可变 label。
15. 深树逐 node 输出 64-key 行会放大 console；可在不改变 `Solution` 内不可变 rows 和
    solution 文件的前提下增加显式 quiet-console 选项。不能默认只输出 tree row，因为这会
    丢失 child-specific Phase-I、cut-family 和 workload 证据。
16. backward suffix 已有 `F(t)=max(t+a,b)` 两参数资源；merge 性能优化可以先用它做 O(1)
    duration filter，但在移除完整路径 replay 前必须保留资源值与 replay 的一致性回归，不能
    为省一次路径扫描重新引入错误支配。
17. n>40 SR separation 应预计算每对请求和每个已服务 triple 的 fractional activity，再按
    `pair(a,b)+pair(a,c)+pair(b,c)-2*triple(a,b,c)` 计算 elementary triple coefficient；
    这既恢复论文规模，又避免 `C(n,3) * columns` 的重复扫描。
18. arc-reduced pricer 已复用现有标签队列并绑定当前 dual/model version。`631b8b7` 的 n=12
    paper profile 实测 heuristic 11 calls 生成 1132 列，exact 4 calls 生成 78 列；可基于
    candidate/retained/rejected、labels、merge 和 time 字段研究自适应 K、按 dual 分布调节
    每节点预算、mask 增量更新和早停。优化只能减少 heuristic workload，不能跳过最终 exact pass。
19. `e32bc07`/`631b8b7` 已把 exact 与 heuristic workload 拆成 64-key v1/39-key v2 两个固定 schema。后续性能
    提交应同时比较两行：若 heuristic 更快但导致 exact calls、exact labels 或总列池显著增加，
    不能只报告 heuristic 自身时间。树级比较还必须验证 node 行求和等于 tree 行。
20. `dfa6330`/`e32bc07`/`631b8b7` 已用 `SOLVER_CONFIG` 一次性打印 paper exact profile 的 NG、robust/SR、strategy、
    raw ignore-open、branch/cut order 和所有 pricing limit；性能比较仍必须把该配置和 Git commit 一起保存，
    避免不同默认值的运行被错误放在同一论文表格中。
21. ignore-open A/B 将 labels created 从208降到157，但这个比例只来自 tiny fixture。可研究按
    当前 dual 下的 open-request 频率或预计 label pressure 自适应开启该 heuristic；任何动态
    开关仍只能影响 `HEURISTIC_ARC_REDUCED`，并必须由 v2 actual dominance 字段证明每次实际模式。
22. RC-family 两阶段调度实现后，Stage A 和 Stage B 不应重复重建可复用的 route coefficient、
    active-row signature 和 warm columns。优化前先用 node-stage aggregate 证明两阶段数学结果等价，
    再考虑复用 master/basis；不能为了省一次 CG 把“车辆分数时先 branch”的论文控制流折叠掉。
23. 随机 2-path 的主要成本不是 RNG，而是反复计算 set outflow 和 ordered feasibility。应先缓存
    directed fractional arc-flow matrix、BitSet signature 和 complete feasibility result；噪声只作用于
    greedy score，真实 violation 永远用原 flow。这样既复现论文随机协议，也避免 trial 数线性放大
    exact feasibility 搜索。
24. Table 2 same-dual replay 会受到 JVM warm-up、GC 和六策略执行顺序影响。实验 runner 应固定
    strategy rotation、记录 warm-up policy 和完整环境，并保证 replay 不修改 CG 状态；否则结构化
    输出再完整也不能与论文的同一 ESPPRC 比较口径对应。
25. RC+ 不改变坐标，因此 travel matrix 数值不变；当前派生仍通过构造器重新计算完整矩阵以保持
    简单和可靠。若 profiling 表明确有收益，可在先消除 `getTravelTimes()` 可变数组暴露、建立
    不可变矩阵所有权后复用 travel matrix，只重算 time-window feasible arcs。不得共享可被调用方
    修改的二维数组，也不得因复用矩阵跳过 depot/customer due 放宽后的 arc 可行性重建。

总原则：先证明节点和路线没有被错误接受或遗漏，再优化内存、队列、merge 和 RMP。任何
会减少可搜索路线但缺少等价性证明的优化，都只能作为 heuristic 选项，不能进入 exact
lower-bound 或 BCP optimality 门控。
