terraform {
  required_version = ">= 1.10, < 2.0"
  required_providers {
    aws = {
      source  = "hashicorp/aws"
      version = "5.100.0"
    }
  }
}

provider "aws" {
  region = "ap-south-1"
  default_tags {
    tags = { Project = "DocketTrail", Environment = "staging" }
  }
}

variable "reviewed_monthly_usd" {
  type = number
  validation {
    condition     = var.reviewed_monthly_usd > 0 && var.reviewed_monthly_usd <= 50
    error_message = "Review a positive estimate within the 50 USD lab limit."
  }
}

variable "alert_email" {
  type      = string
  sensitive = true
}

resource "aws_budgets_budget" "lab" {
  name         = "docket-staging"
  budget_type  = "COST"
  limit_amount = "50"
  limit_unit   = "USD"
  time_unit    = "MONTHLY"
  notification {
    comparison_operator        = "GREATER_THAN"
    threshold                  = 80
    threshold_type             = "PERCENTAGE"
    notification_type          = "ACTUAL"
    subscriber_email_addresses = [var.alert_email]
  }
}

resource "aws_vpc" "lab" {
  cidr_block           = "10.81.0.0/16"
  enable_dns_hostnames = true
}

resource "aws_subnet" "db" {
  for_each                = { "ap-south-1a" = 1, "ap-south-1b" = 2 }
  vpc_id                  = aws_vpc.lab.id
  availability_zone       = each.key
  cidr_block              = cidrsubnet(aws_vpc.lab.cidr_block, 8, each.value)
  map_public_ip_on_launch = false
}

resource "aws_db_subnet_group" "private" {
  subnet_ids = [for subnet in aws_subnet.db : subnet.id]
}

resource "aws_security_group" "app" {
  vpc_id = aws_vpc.lab.id
}

resource "aws_security_group" "db" {
  vpc_id = aws_vpc.lab.id
  ingress {
    protocol        = "tcp"
    from_port       = 5432
    to_port         = 5432
    security_groups = [aws_security_group.app.id]
  }
}

resource "aws_vpc_security_group_egress_rule" "database" {
  security_group_id            = aws_security_group.app.id
  referenced_security_group_id = aws_security_group.db.id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
}

resource "aws_db_instance" "lab" {
  depends_on                  = [aws_budgets_budget.lab]
  identifier                  = "docket-staging"
  engine                      = "postgres"
  instance_class              = "db.t4g.micro"
  allocated_storage           = 20
  db_name                     = "docket"
  username                    = "docket_migrator"
  manage_master_user_password = true
  storage_encrypted           = true
  publicly_accessible         = false
  db_subnet_group_name        = aws_db_subnet_group.private.name
  vpc_security_group_ids      = [aws_security_group.db.id]
  backup_retention_period     = 7
  deletion_protection         = true
  skip_final_snapshot         = false
  final_snapshot_identifier   = "docket-staging-final"
  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_ecr_repository" "core" {
  name                 = "docket-staging"
  image_tag_mutability = "IMMUTABLE"
  image_scanning_configuration {
    scan_on_push = true
  }
}
