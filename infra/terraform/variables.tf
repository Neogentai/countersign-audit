variable "region" {
  description = "AWS region. Use an AWS GovCloud (US) region for IL-level or ITAR data."
  type        = string
  default     = "us-east-1"
}

variable "kubernetes_version" {
  description = "EKS Kubernetes version (a currently supported minor)."
  type        = string
}

variable "aurora_engine_version" {
  description = "Aurora PostgreSQL engine version; match the local major (18) where Aurora offers it."
  type        = string
}

variable "aurora_parameter_family" {
  description = "Parameter group family matching aurora_engine_version, e.g. aurora-postgresql18."
  type        = string
}

variable "db_instance_class" {
  description = "Aurora instance class for writer and reader."
  type        = string
  default     = "db.r7g.large"
}

variable "rds_proxy_role_arn" {
  description = "IAM role RDS Proxy assumes to read the cluster's master-user secret."
  type        = string
}

variable "archive_retention_years" {
  description = "WORM retention for archived audit partitions."
  type        = number
  default     = 7
}

variable "requests_per_5_minutes_per_ip" {
  description = "WAF rate-based rule limit per client IP."
  type        = number
  default     = 20000
}
