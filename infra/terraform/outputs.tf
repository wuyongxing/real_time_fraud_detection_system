output "aws_region" {
  description = "AWS region used by the deployment"
  value       = var.aws_region
}

output "cluster_name" {
  description = "EKS cluster name"
  value       = module.eks.cluster_name
}

output "cluster_endpoint" {
  description = "EKS API endpoint"
  value       = module.eks.cluster_endpoint
}

output "kubernetes_namespace" {
  description = "Namespace expected by the Helm chart and IRSA roles"
  value       = var.kubernetes_namespace
}

output "ecr_repository_url" {
  description = "ECR repository for the service image"
  value       = aws_ecr_repository.application.repository_url
}

output "sqs_queue_url" {
  description = "Transaction queue URL"
  value       = aws_sqs_queue.transactions.url
}

output "sqs_dlq_url" {
  description = "Dead-letter queue URL"
  value       = aws_sqs_queue.dlq.url
}

output "sns_topic_arn" {
  description = "Fraud alert topic ARN"
  value       = aws_sns_topic.alerts.arn
}

output "idempotency_table_name" {
  description = "DynamoDB processed-transaction table"
  value       = aws_dynamodb_table.processed_transactions.name
}

output "cloudwatch_log_group" {
  description = "CloudWatch log group used by the service"
  value       = aws_cloudwatch_log_group.application.name
}

output "api_role_arn" {
  description = "IRSA role ARN for the API service account"
  value       = aws_iam_role.api.arn
}

output "worker_role_arn" {
  description = "IRSA role ARN for the worker service account"
  value       = aws_iam_role.worker.arn
}

output "api_service_account" {
  description = "Service account name expected by the API IRSA role"
  value       = var.api_service_account
}

output "worker_service_account" {
  description = "Service account name expected by the worker IRSA role"
  value       = var.worker_service_account
}

output "configure_kubectl" {
  description = "Command that writes the kubeconfig context"
  value       = "aws eks update-kubeconfig --region ${var.aws_region} --name ${module.eks.cluster_name}"
}
