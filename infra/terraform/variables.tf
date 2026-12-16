variable "aws_region" {
  description = "AWS region for the cluster and managed services"
  type        = string
  default     = "us-east-1"
}

variable "project_name" {
  description = "Short project name used as a resource prefix"
  type        = string
  default     = "fraud-detection"
}

variable "environment" {
  description = "Deployment environment suffix"
  type        = string
  default     = "dev"
}

variable "cluster_version" {
  description = "Amazon EKS Kubernetes version"
  type        = string
  default     = "1.36"
}

variable "availability_zone_count" {
  description = "Number of availability zones used by the VPC and node group"
  type        = number
  default     = 2

  validation {
    condition     = var.availability_zone_count >= 2 && var.availability_zone_count <= 3
    error_message = "The cluster needs at least two availability zones."
  }
}

variable "vpc_cidr" {
  description = "CIDR block for the EKS VPC"
  type        = string
  default     = "10.20.0.0/16"
}

variable "single_nat_gateway" {
  description = "Use one NAT gateway to reduce cost; false keeps one NAT gateway per AZ"
  type        = bool
  default     = false
}

variable "node_instance_type" {
  description = "Instance type for the EKS managed node group"
  type        = string
  default     = "c7i-flex.large"
}

variable "node_min_size" {
  description = "Minimum number of worker nodes"
  type        = number
  default     = 2
}

variable "node_desired_size" {
  description = "Desired number of worker nodes"
  type        = number
  default     = 2
}

variable "node_max_size" {
  description = "Maximum number of worker nodes"
  type        = number
  default     = 4
}

variable "kubernetes_namespace" {
  description = "Namespace where the Helm chart is installed"
  type        = string
  default     = "fraud-detection"
}

variable "api_service_account" {
  description = "Service account name for the ingestion API; must match Helm values"
  type        = string
  default     = "fraud-api"
}

variable "worker_service_account" {
  description = "Service account name for the detection worker; must match Helm values"
  type        = string
  default     = "fraud-worker"
}

variable "alert_email" {
  description = "Optional email address subscribed to the fraud alert SNS topic"
  type        = string
  default     = ""
}

variable "log_retention_days" {
  description = "Retention period for the application CloudWatch log group"
  type        = number
  default     = 14
}

variable "cluster_endpoint_public_access_cidrs" {
  description = "CIDR blocks allowed to reach the public EKS API endpoint"
  type        = list(string)
  default     = ["0.0.0.0/0"]
}
