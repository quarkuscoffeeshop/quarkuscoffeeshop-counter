# quarkusdroneshop-counter の Pipeline

このアプリの Pipeline (Tekton) を、リポジトリの中に置いています (`developerhub-skeleton` と同じ構成)。

| パス | 内容 |
|---|---|
| `pipeline/deploy-pipeline.yaml` | Pipeline 本体と PipelineRun |
| `pvc/pvc.yml` | ワークスペースの PVC |
| `resources/droneshop-configmap.yaml` | `quarkusdroneshop-demo` の `droneshop-config` |
| `kustomization.yaml` | 上の 3 つ |

共通の Task・RBAC は、`tekton-pipelines/common-functions` に 1 か所だけあります (このリポジトリには置きません)。

## 適用

```bash
kustomize build ../tekton-pipelines/common-functions | oc apply -f -    # 共通の Task (先に 1 回)
kustomize build pipeline/quarkusdroneshop-counter | oc apply -f -
```
