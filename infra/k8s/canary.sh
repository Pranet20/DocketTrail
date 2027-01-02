set -euo pipefail
sed '/^apiVersion: autoscaling/q' infra/k8s/core.yaml |
  sed -e '/^apiVersion: autoscaling/d' -e 's/replicas: 2/replicas: 1/' \
      -e 's/^  name: core$/  name: canary/' -e 's/app: core/app: canary/g'
