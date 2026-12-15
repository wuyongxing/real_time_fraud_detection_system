SHELL := /bin/bash

.PHONY: build test integration local-up local-down local-demo local-load helm-lint tf-fmt tf-validate

build:
	./mvnw -B -ntp package -DskipTests

test:
	./mvnw -B -ntp test

integration:
	./scripts/run-integration-tests.sh

local-up:
	./scripts/local-aws-up.sh

local-down:
	./scripts/local/moto-down.sh

local-demo:
	./scripts/local/demo.sh

local-load:
	./scripts/local/load-test.sh

helm-lint:
	helm lint deploy/helm/fraud-detection

tf-fmt:
	terraform -chdir=infra/terraform fmt -recursive

tf-validate:
	terraform -chdir=infra/terraform init -backend=false
	terraform -chdir=infra/terraform validate
