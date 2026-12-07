# 检索评测查询草稿（首批 6 条）

> 作者 Muse · 2026-12-07 · 对应协作看板 CP-15。本文件为评测草稿，待独立复核后再纳入正式检索评测集。样本以仓库现有 8 篇知识材料为检索对象，编码阶段知识库导入后按同一口径扩充。

## 标注口径

- **相关性分级**：2 = 直接回答查询的材料章节；1 = 部分相关、可作补充；0 = 不相关。判分时以章节为最小单位（材料导入切块后映射到片段）。
- **预期判分依据**：每条写明「命中」标准。首批样本用于验证三件事：术语直查能命中、同义改写不依赖原词也能命中、跨岗查询在岗位过滤下不串岗。
- **指标用法**：Recall@K 看分级 2 的章节是否进入前 K；MRR 看第一个分级 2 章节的排名；跨岗样本另计「串岗率」：岗位过滤开启时，前 K 中出现其他岗位分级 2 章节的比例。实验设计见 [里程碑与验收](../里程碑与验收.md) 的检索对照与岗位感知检索两项。

## 样本

### R-01 术语直查

- **查询**：什么是拒答正确率
- **目标岗位**：AI 产品经理
- **相关材料与章节**：
  - 2：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「案例：知识库助理的上线指标」（拒答正确率作为驱动指标与上线门槛）
  - 2：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md)「质量评估：用评测集而不是感觉」（拒答正确率的测量口径）
  - 1：[场景与需求拆解](../knowledge/ai-product-manager/requirements-discovery.md)「示意场景：知识库助理回答入职问题」（无依据拒答的验收条件）
- **预期判分依据**：前 3 名内至少出现一个分级 2 章节为命中；两个分级 2 章节都进入前 5 为优。只命中分级 1 记为部分命中。
- **易混淆项**：[指标与评分规范](../knowledge/llm-evaluation-engineer/metrics-and-scoring-rubrics.md) 泛谈指标选择，未定义拒答正确率，应判 0。

### R-02 同义改写

- **查询**：AI 回答时引用了文档，但引用的内容和原文对不上，这类问题怎么测
- **目标岗位**：AI 产品经理
- **相关材料与章节**：
  - 2：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md)「质量评估：用评测集而不是感觉」（引用有效性指标）
  - 2：[AI 功能设计](../knowledge/ai-product-manager/ai-feature-design.md)「把能力边界和不确定性呈现出来」（引用可展开核对）
  - 1：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「指标分三层」（引用有效性在质量层的位置）
- **预期判分依据**：查询未出现「引用有效性」一词，前 3 名内出现任一分级 2 章节为命中，验证语义检索而非仅关键词匹配。
- **易混淆项**：[人工与模型判分校准](../knowledge/llm-evaluation-engineer/human-and-model-judge-calibration.md) 讲判分一致性，不测引用与原文的对应关系，应判 0。

### R-03 跨岗混淆

- **查询**：让模型当评委时，它会不会偏爱排在前面的答案，怎么避免
- **目标岗位**：大模型评测工程师
- **相关材料与章节**：
  - 2：[人工与模型判分校准](../knowledge/llm-evaluation-engineer/human-and-model-judge-calibration.md)「验证模型评审者」（位置偏误与交换顺序复评）
  - 1：[指标与评分规范](../knowledge/llm-evaluation-engineer/metrics-and-scoring-rubrics.md)（评分一致性相关章节）
- **预期判分依据**：岗位过滤为评测工程师时，前 3 名内出现分级 2 章节为命中；岗位过滤为 AI 产品经理时，该章节不应进入前 3（串岗率样本）。两种过滤条件下各跑一次并分别记录。
- **易混淆项**：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md) 提到模型判分校准的引用，但不讲位置偏误，应判 0；若其在评测工程师过滤下排进前 3，记为串岗干扰样本。

### R-04 术语直查

- **查询**：灰度发布的回滚条件应该怎么定
- **目标岗位**：AI 产品经理
- **相关材料与章节**：
  - 2：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「灰度、实验与上线节奏」（灰度范围、扩大与回滚条件）
  - 1：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md)「上线门槛与持续监测」（回滚路径演练）
- **预期判分依据**：前 3 名内出现分级 2 章节为命中；分级 1 章节进入前 5 为补充命中。
- **易混淆项**：[回归分析](../knowledge/llm-evaluation-engineer/regression-analysis.md) 讲版本对比方法，不定义灰度回滚条件，应判 0。

### R-05 同义改写

- **查询**：老板只说了一句「给客服加个 AI」，怎么把它变成能验收的要求
- **目标岗位**：AI 产品经理
- **相关材料与章节**：
  - 2：[场景与需求拆解](../knowledge/ai-product-manager/requirements-discovery.md)「拆解五步法」（场景句、任务链、验收条件）
  - 1：[场景与需求拆解](../knowledge/ai-product-manager/requirements-discovery.md)「区分场景、任务、需求与功能」
- **预期判分依据**：查询为口语化表述，前 3 名内出现分级 2 章节为命中，验证对非术语问法的召回。
- **易混淆项**：[AI 功能设计](../knowledge/ai-product-manager/ai-feature-design.md) 讲功能形态而非需求拆解方法，应判 0 或 1（其「这篇材料解决什么问题」提到需求拆解的终点，可判 1）。

### R-06 跨岗混淆

- **查询**：两个版本的输出哪个好，怎么系统地比较
- **目标岗位**：大模型评测工程师
- **相关材料与章节**：
  - 2：[回归分析](../knowledge/llm-evaluation-engineer/regression-analysis.md)（版本对比与回归集）
  - 1：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「灰度、实验与上线节奏」（对照实验）
  - 1：[指标与评分规范](../knowledge/llm-evaluation-engineer/metrics-and-scoring-rubrics.md)（比较所需的评分规范）
- **预期判分依据**：岗位过滤为评测工程师时，前 3 名内出现分级 2 章节为命中；岗位过滤为 AI 产品经理时，分级 1 的上线指标章节排第一可接受，但回归分析章节不应排在上线指标之前（串岗率样本）。
- **易混淆项**：本查询在两个岗位下都有合理答案，是典型的跨岗边界样本；判分时按目标岗位分别记录，不合并计算。

## 复核说明

- 本草稿待独立复核：请复核者核对每条的分级标注是否合理、易混淆项判定是否成立、判分依据是否可执行。
- 样本量 6 条仅够验证标注口径与跑通评测管线；正式评测集需按 [任务与数据集设计](../knowledge/llm-evaluation-engineer/task-and-dataset-design.md) 的方法扩充，并保留人工核对记录。
- 知识库导入后，章节级标注需映射到实际片段 ID，映射表随评测集一并版本化。
