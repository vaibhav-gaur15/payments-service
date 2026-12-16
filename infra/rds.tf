resource "aws_db_subnet_group" "main" {
  name       = var.name
  subnet_ids = aws_subnet.private[*].id
}

resource "aws_db_parameter_group" "pg17" {
  name   = "${var.name}-pg17"
  family = "postgres17"
  parameter {
    name  = "log_min_duration_statement"
    value = "250" # log statements slower than 250 ms
  }
  parameter {
    name  = "idle_in_transaction_session_timeout"
    value = "30000" # a stuck transaction must not hold row locks forever
  }
}

# The master password is generated and rotated by RDS in Secrets Manager; it never appears in state or code.
resource "aws_db_instance" "main" {
  identifier                   = var.name
  engine                       = "postgres"
  engine_version               = "17"
  instance_class               = var.db_instance_class
  allocated_storage            = 50
  max_allocated_storage        = 500
  storage_type                 = "gp3"
  storage_encrypted            = true
  db_name                      = "payments"
  username                     = "payments"
  manage_master_user_password  = true
  multi_az                     = true
  db_subnet_group_name         = aws_db_subnet_group.main.name
  vpc_security_group_ids       = [aws_security_group.db.id]
  parameter_group_name         = aws_db_parameter_group.pg17.name
  backup_retention_period      = 7
  deletion_protection          = true
  performance_insights_enabled = true
  skip_final_snapshot          = false
  final_snapshot_identifier    = "${var.name}-final"
  auto_minor_version_upgrade   = true
}
