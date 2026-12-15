# SKETCH ONLY (optional stretch in the brief): the proposed AWS topology for countersign-audit.
# Not applied, and not run through `terraform validate` (no Terraform CLI in the exercise environment).
# Kubernetes objects (Deployment, HPA, Ingress, Flyway migration Job) would live in a Helm chart.

terraform {
  required_version = ">= 1.9"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "~> 6.0"
    }
  }
}

provider "aws" {
  region = var.region
}

locals {
  name = "countersign-audit"
  tags = { Service = local.name, ManagedBy = "terraform" }
}

data "aws_availability_zones" "available" {
  state = "available"
}

data "aws_caller_identity" "current" {}

# ---- Encryption key for everything at rest (DB, archive, images) ------------------------------------
resource "aws_kms_key" "data" {
  description             = "${local.name} data at rest"
  enable_key_rotation     = true
  deletion_window_in_days = 30
  tags                    = local.tags
}

# ---- Network: 3 AZs; app and database in private subnets, only the ALB is public ---------------------
module "vpc" {
  source  = "terraform-aws-modules/vpc/aws"
  version = "~> 6.0"

  name             = local.name
  cidr             = "10.40.0.0/16"
  azs              = slice(data.aws_availability_zones.available.names, 0, 3)
  private_subnets  = ["10.40.0.0/19", "10.40.32.0/19", "10.40.64.0/19"]
  public_subnets   = ["10.40.96.0/22", "10.40.100.0/22", "10.40.104.0/22"]
  database_subnets = ["10.40.112.0/22", "10.40.116.0/22", "10.40.120.0/22"]

  enable_nat_gateway     = true
  one_nat_gateway_per_az = true # an AZ outage must not cut the other AZs' egress
  tags                   = local.tags
}

# ---- Compute: EKS, the platform's existing runtime. Stateless replicas spread over 3 AZs + HPA --------
module "eks" {
  source  = "terraform-aws-modules/eks/aws"
  version = "~> 21.0"

  name               = local.name
  kubernetes_version = var.kubernetes_version
  vpc_id             = module.vpc.vpc_id
  subnet_ids         = module.vpc.private_subnets

  eks_managed_node_groups = {
    app = {
      instance_types = ["m7i.large"]
      min_size       = 3 # one per AZ
      max_size       = 12
      desired_size   = 3
    }
  }
  tags = local.tags
}

resource "aws_ecr_repository" "app" {
  name                 = local.name
  image_tag_mutability = "IMMUTABLE" # a deployed tag always means the same bits
  image_scanning_configuration {
    scan_on_push = true
  }
  encryption_configuration {
    encryption_type = "KMS"
    kms_key         = aws_kms_key.data.arn
  }
  tags = local.tags
}

# ---- Event store: Aurora PostgreSQL. A commit is acknowledged only after a 4-of-6 quorum across 3 AZs --
resource "aws_security_group" "db" {
  name   = "${local.name}-db"
  vpc_id = module.vpc.vpc_id
  ingress {
    description     = "Postgres from EKS nodes only"
    from_port       = 5432
    to_port         = 5432
    protocol        = "tcp"
    security_groups = [module.eks.node_security_group_id]
  }
  tags = local.tags
}

resource "aws_rds_cluster_parameter_group" "audit" {
  name   = local.name
  family = var.aurora_parameter_family
  parameter {
    name  = "idle_in_transaction_session_timeout"
    value = "60000"
  }
  parameter {
    name  = "log_min_duration_statement"
    value = "500"
  }
  parameter {
    name         = "shared_preload_libraries"
    value        = "pg_stat_statements"
    apply_method = "pending-reboot"
  }
  tags = local.tags
}

resource "aws_rds_cluster" "audit" {
  cluster_identifier                  = local.name
  engine                              = "aurora-postgresql"
  engine_version                      = var.aurora_engine_version
  database_name                       = "audit"
  master_username                     = "audit_admin"
  manage_master_user_password         = true # stored and rotated in Secrets Manager, never in Terraform state
  iam_database_authentication_enabled = true
  storage_encrypted                   = true
  kms_key_id                          = aws_kms_key.data.arn
  db_subnet_group_name                = module.vpc.database_subnet_group_name
  vpc_security_group_ids              = [aws_security_group.db.id]
  db_cluster_parameter_group_name     = aws_rds_cluster_parameter_group.audit.name
  backup_retention_period             = 35 # point-in-time restore window
  deletion_protection                 = true
  copy_tags_to_snapshot               = true
  enabled_cloudwatch_logs_exports     = ["postgresql"]
  tags                                = local.tags
}

# Writer + reader in different AZs: the reader is the failover target and can serve auditor queries
# once bounded staleness is acceptable (see README, query consistency).
resource "aws_rds_cluster_instance" "audit" {
  count                        = 2
  identifier                   = "${local.name}-${count.index}"
  cluster_identifier           = aws_rds_cluster.audit.id
  instance_class               = var.db_instance_class
  engine                       = aws_rds_cluster.audit.engine
  engine_version               = aws_rds_cluster.audit.engine_version
  performance_insights_enabled = true
  tags                         = local.tags
}

# RDS Proxy multiplexes many pods' pools onto few database connections and shortens failover for clients.
resource "aws_db_proxy" "audit" {
  name                   = local.name
  engine_family          = "POSTGRESQL"
  role_arn               = var.rds_proxy_role_arn # may read the cluster's master secret
  vpc_subnet_ids         = module.vpc.database_subnets
  vpc_security_group_ids = [aws_security_group.db.id]
  require_tls            = true
  auth {
    auth_scheme = "SECRETS"
    secret_arn  = aws_rds_cluster.audit.master_user_secret[0].secret_arn
    iam_auth    = "REQUIRED"
  }
  tags = local.tags
}

resource "aws_db_proxy_default_target_group" "audit" {
  db_proxy_name = aws_db_proxy.audit.name
  connection_pool_config {
    max_connections_percent   = 90
    connection_borrow_timeout = 2 # seconds; matches the app's fast-503 backpressure
  }
}

resource "aws_db_proxy_target" "audit" {
  db_proxy_name         = aws_db_proxy.audit.name
  target_group_name     = aws_db_proxy_default_target_group.audit.name
  db_cluster_identifier = aws_rds_cluster.audit.id
}

# ---- Archive: expired monthly partitions exported as Parquet, WORM-locked, queryable with Athena -------
resource "aws_s3_bucket" "archive" {
  bucket              = "${local.name}-archive-${data.aws_caller_identity.current.account_id}"
  object_lock_enabled = true
  tags                = local.tags
}

resource "aws_s3_bucket_object_lock_configuration" "archive" {
  bucket = aws_s3_bucket.archive.id
  rule {
    default_retention {
      mode  = "COMPLIANCE" # nobody, including root, can shorten retention or delete early
      years = var.archive_retention_years
    }
  }
}

resource "aws_s3_bucket_server_side_encryption_configuration" "archive" {
  bucket = aws_s3_bucket.archive.id
  rule {
    apply_server_side_encryption_by_default {
      sse_algorithm     = "aws:kms"
      kms_master_key_id = aws_kms_key.data.arn
    }
  }
}

resource "aws_s3_bucket_public_access_block" "archive" {
  bucket                  = aws_s3_bucket.archive.id
  block_public_acls       = true
  block_public_policy     = true
  ignore_public_acls      = true
  restrict_public_buckets = true
}

resource "aws_s3_bucket_lifecycle_configuration" "archive" {
  bucket = aws_s3_bucket.archive.id
  rule {
    id     = "cold-after-90-days"
    status = "Enabled"
    filter {}
    transition {
      days          = 90
      storage_class = "GLACIER_IR"
    }
  }
}

# ---- Edge protection: attached to the ALB that the AWS Load Balancer Controller creates for the Ingress
#      (annotation alb.ingress.kubernetes.io/wafv2-acl-arn). Rate limit per client IP -> 429 at the edge.
resource "aws_wafv2_web_acl" "api" {
  name  = local.name
  scope = "REGIONAL"
  default_action {
    allow {}
  }
  rule {
    name     = "aws-common"
    priority = 1
    override_action {
      none {}
    }
    statement {
      managed_rule_group_statement {
        vendor_name = "AWS"
        name        = "AWSManagedRulesCommonRuleSet"
      }
    }
    visibility_config {
      cloudwatch_metrics_enabled = true
      metric_name                = "aws-common"
      sampled_requests_enabled   = true
    }
  }
  rule {
    name     = "rate-limit"
    priority = 2
    action {
      block {}
    }
    statement {
      rate_based_statement {
        limit              = var.requests_per_5_minutes_per_ip
        aggregate_key_type = "IP"
      }
    }
    visibility_config {
      cloudwatch_metrics_enabled = true
      metric_name                = "rate-limit"
      sampled_requests_enabled   = true
    }
  }
  visibility_config {
    cloudwatch_metrics_enabled = true
    metric_name                = local.name
    sampled_requests_enabled   = true
  }
  tags = local.tags
}

# Phase 2, when one Aurora writer is no longer enough: an MSK cluster in front of the database, with
# the API appending events (acks=all) and idempotent consumers batching them into Postgres using the
# same ON CONFLICT rule. Omitted here because it changes the acknowledgement/visibility contract.

output "db_proxy_endpoint" {
  value = aws_db_proxy.audit.endpoint
}

output "ecr_repository_url" {
  value = aws_ecr_repository.app.repository_url
}

output "waf_acl_arn" {
  value = aws_wafv2_web_acl.api.arn
}
