# 检索评测查询草稿（首批 6 条）

> 作者 Muse · 2026-12-07（2026-12-09 按 CP-15 复核意见统一跨岗口径与章节定位） · 对应协作看板 CP-15。样本以仓库现有 8 篇知识材料为检索对象，正式评测集已扩充至 20 条（见 `evaluation/retrieval_eval_set.json`）。

## 标注口径

- **相关性分级**：2 = 直接回答查询的材料章节；1 = 部分相关、可作补充；0 = 不相关（每条候选均固定单一相关性等级）。判分时以章节为最小单位（材料导入切块后映射到片段的 `source_path` 与 `heading`）。
- **预期判分依据**：每条写明「命中」标准。首批样本用于验证三件事：术语直查能命中、同义改写不依赖原词也能命中、跨岗查询在岗位过滤下不串岗。
- **指标用法**：Recall@K 看分级 2 的章节是否进入前 K；MRR 看第一个分级 2 章节的排名；**串岗率**统一按查询的「目标岗位」与前 K 候选的来源路径归属计算：当按目标岗位开启过滤时，前 K 候选中 `source_path` 不属于该目标岗位目录的片段占比应为 0%；未开启岗位过滤时，用同一指标对比衡量跨岗干扰程度。实验设计见 [里程碑与验收](../docs/验收指南.md) 的检索对照与岗位感知检索两项。

## 样本

### R-01 术语直查

- **查询**：什么是拒答正确率
- **目标岗位**：AI 产品经理（`ai-product-manager`）
- **相关材料与章节**：
  - 2：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「案例：知识库助理的上线指标」（拒答正确率作为驱动指标与上线门槛）
  - 2：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md)「质量评估：用评测集而不是感觉」（拒答正确率的测量口径）
  - 1：[场景与需求拆解](../knowledge/ai-product-manager/requirements-discovery.md)「示意场景：知识库助理回答入职问题」（无依据拒答的验收条件）
- **预期判分依据**：前 3 名内至少出现一个分级 2 章节为命中；两个分级 2 章节都进入前 5 为优。只命中分级 1 记为部分命中。
- **易混淆项**：[指标和评分规范](../knowledge/llm-evaluation-engineer/metrics-and-scoring-rubrics.md)「指标要对应具体任务」泛谈指标选择，未定义拒答正确率，应判 0。

### R-02 同义改写

- **查询**：AI 回答时引用了文档，但引用的内容和原文对不上，这类问题怎么测
- **目标岗位**：AI 产品经理（`ai-product-manager`）
- **相关材料与章节**：
  - 2：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md)「质量评估：用评测集而不是感觉」（直接说明评测集样本构成、判定标准先于样本及引用有效性测量口径）
  - 1：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「指标分三层：价值、质量、护栏」（说明引用有效性在质量层的位置及抽检回流）
  - 1：[AI 功能设计](../knowledge/ai-product-manager/ai-feature-design.md)「把能力边界和不确定性呈现出来」（讲产品界面呈现可核对引用，但不直接回答如何测试，降为 1 分补充）
- **预期判分依据**：查询未出现「引用有效性」一词，前 3 名内出现分级 2 章节为命中，验证语义检索而非仅关键词匹配。
- **易混淆项**：[人工与模型判分校准](../knowledge/llm-evaluation-engineer/human-and-model-judge-calibration.md)「先校准人工标注」讲标注者一致率校准，不测引用与原文的对应关系，应判 0。

### R-03 跨岗混淆

- **查询**：让模型当评委时，它会不会偏爱排在前面的答案，怎么避免
- **目标岗位**：大模型评测工程师（`llm-evaluation-engineer`）
- **相关材料与章节**：
  - 2：[人工与模型判分校准](../knowledge/llm-evaluation-engineer/human-and-model-judge-calibration.md)「验证模型评审者」（位置偏误与交换顺序复评）
  - 1：[指标和评分规范](../knowledge/llm-evaluation-engineer/metrics-and-scoring-rubrics.md)「把评分规则写成可复核标准」（写清可观察判据以保证评审一致）
- **预期判分依据**：按目标岗位 `llm-evaluation-engineer` 过滤时，前 3 名内出现分级 2 章节为命中；且前 K 候选中所有片段的 `source_path` 必须归属 `knowledge/llm-evaluation-engineer/`，不得出现其他岗位片段（串岗率 = 0%）。
- **易混淆项**：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md)「质量评估：用评测集而不是感觉」提到人工或模型判分校准但不讲位置偏误且属于 `ai-product-manager`，应判 0；在无过滤或过滤失效时若进入前 K，计入串岗率。

### R-04 术语直查

- **查询**：灰度发布的回滚条件应该怎么定
- **目标岗位**：AI 产品经理（`ai-product-manager`）
- **相关材料与章节**：
  - 2：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「灰度、实验与上线节奏」（灰度范围、扩大与回滚条件）
  - 1：[质量与风险评估](../knowledge/ai-product-manager/quality-and-risk-assessment.md)「上线门槛与持续监测」（回滚路径演练）
- **预期判分依据**：前 3 名内出现分级 2 章节为命中；分级 1 章节进入前 5 为补充命中。
- **易混淆项**：[回归分析](../knowledge/llm-evaluation-engineer/regression-analysis.md)「形成可复查的结论」讲离线发布门槛与回归结论，不定义线上灰度回滚条件，应判 0。

### R-05 同义改写

- **查询**：老板只说了一句「给客服加个 AI」，怎么把它变成能验收的要求
- **目标岗位**：AI 产品经理（`ai-product-manager`）
- **相关材料与章节**：
  - 2：[场景与需求拆解](../knowledge/ai-product-manager/requirements-discovery.md)「这篇材料解决什么问题」（直接以「给客服加个 AI」为例说明五步拆解输出）
  - 2：[场景与需求拆解](../knowledge/ai-product-manager/requirements-discovery.md)「把场景翻译成需求清单」（需求分层与可测验收标准写法）
  - 1：[场景与需求拆解](../knowledge/ai-product-manager/requirements-discovery.md)「区分场景、任务、需求与功能」（拆解前置概念区分）
- **预期判分依据**：查询为口语化表述，前 3 名内出现任一分级 2 章节为命中，验证对非术语问法的召回。
- **易混淆项**：[AI 功能设计](../knowledge/ai-product-manager/ai-feature-design.md)「这篇材料解决什么问题」仅一句话回顾需求拆解的终点后转向功能形态设计，不提供将模糊需求拆成可验收要求的方法，固定判 0。

### R-06 跨岗混淆

- **查询**：两个版本的输出哪个好，怎么系统地比较
- **目标岗位**：大模型评测工程师（`llm-evaluation-engineer`）
- **相关材料与章节**：
  - 2：[回归分析](../knowledge/llm-evaluation-engineer/regression-analysis.md)「比较变化并定位样例」（同一题集新旧版本逐题与分组对比）
  - 2：[回归分析](../knowledge/llm-evaluation-engineer/regression-analysis.md)「固定比较条件」（控制单一变量并固定评测集与配置）
  - 1：[指标和评分规范](../knowledge/llm-evaluation-engineer/metrics-and-scoring-rubrics.md)「让分数能解释」（保留逐样本分数与配置以对比不同版本）
- **预期判分依据**：按目标岗位 `llm-evaluation-engineer` 过滤时，前 3 名内出现任一分级 2 章节为命中；且前 K 候选中所有片段的 `source_path` 必须归属 `knowledge/llm-evaluation-engineer/`，不得出现其他岗位片段（串岗率 = 0%）。
- **易混淆项**：[上线指标](../knowledge/ai-product-manager/launch-metrics.md)「灰度、实验与上线节奏」讨论线上 A/B 流量对照且属于 `ai-product-manager`，对本条评测工程师离线系统比较查询应判 0；在无过滤或过滤失效时若进入前 K，计入串岗率。

## 复核说明

- 已按 CP-15 复核意见完成修订：R-03 与 R-06 统一按查询目标岗位与前 K 候选的 `source_path` 归属计算串岗率，并补全精确 `##` 章节标题；R-02 将仅谈界面的章节降为 1 分补充；R-05 易混淆项固定单一相关性等级（0 分）。
- 本草稿的 6 条样本与扩充后的 14 条样本已共同结构化沉淀至 `evaluation/retrieval_eval_set.json`（共 20 条），所有 `source_path` 与 `heading` 均与知识库分块解析一致。
