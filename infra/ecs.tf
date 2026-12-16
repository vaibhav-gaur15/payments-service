resource "aws_ecs_cluster" "main" {
  name = var.name
  setting {
    name  = "containerInsights"
    value = "enabled"
  }
}

resource "aws_cloudwatch_log_group" "app" {
  for_each          = toset(["api", "psp"])
  name              = "/ecs/${var.name}/${each.key}"
  retention_in_days = 30
}

# The processor simulator is reachable inside the VPC as psp.<namespace>. A real deployment would point
# PROCESSOR_URL at the actual card processor instead and drop this service.
resource "aws_service_discovery_private_dns_namespace" "internal" {
  name = "${var.name}.internal"
  vpc  = aws_vpc.main.id
}

resource "aws_service_discovery_service" "psp" {
  name = "psp"
  dns_config {
    namespace_id = aws_service_discovery_private_dns_namespace.internal.id
    dns_records {
      type = "A"
      ttl  = 10
    }
  }
}

locals {
  issuer = "https://cognito-idp.${var.region}.amazonaws.com/${aws_cognito_user_pool.merchants.id}"
  log    = {
    for role in ["api", "psp"] : role => {
      logDriver = "awslogs"
      options   = {
        awslogs-group         = aws_cloudwatch_log_group.app[role].name
        awslogs-region        = var.region
        awslogs-stream-prefix = role
      }
    }
  }
}

resource "aws_ecs_task_definition" "api" {
  family                   = "${var.name}-api"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = var.api_cpu
  memory                   = var.api_memory
  execution_role_arn       = aws_iam_role.execution.arn
  task_role_arn            = aws_iam_role.api_task.arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64"
  }
  container_definitions = jsonencode([{
    name         = "api"
    image        = var.image
    essential    = true
    portMappings = [{ containerPort = 8080, protocol = "tcp" }]
    environment  = [
      { name = "APP_ROLE", value = "api" },
      { name = "SPRING_PROFILES_ACTIVE", value = "aws" },
      { name = "AWS_REGION", value = var.region },
      { name = "DB_URL", value = "jdbc:postgresql://${aws_db_instance.main.address}:5432/payments" },
      { name = "DB_USER", value = "payments" },
      { name = "OAUTH_ISSUER", value = local.issuer },
      { name = "OAUTH_JWKS_URI", value = "${local.issuer}/.well-known/jwks.json" },
      { name = "PROCESSOR_URL", value = "http://psp.${aws_service_discovery_private_dns_namespace.internal.name}:8090" },
    ]
    secrets = [
      # RDS keeps the generated password in a JSON secret; ":password::" picks that one key.
      { name = "DB_PASSWORD", valueFrom = "${aws_db_instance.main.master_user_secret[0].secret_arn}:password::" },
    ]
    logConfiguration = local.log["api"]
  }])
}

resource "aws_ecs_service" "api" {
  name                              = "api"
  cluster                           = aws_ecs_cluster.main.id
  task_definition                   = aws_ecs_task_definition.api.arn
  desired_count                     = var.api_min_tasks
  launch_type                       = "FARGATE"
  health_check_grace_period_seconds = 60
  network_configuration {
    subnets          = aws_subnet.private[*].id
    security_groups  = [aws_security_group.api.id]
    assign_public_ip = false
  }
  load_balancer {
    target_group_arn = aws_lb_target_group.api.arn
    container_name   = "api"
    container_port   = 8080
  }
  # A deploy whose tasks never turn healthy is rolled back automatically.
  deployment_circuit_breaker {
    enable   = true
    rollback = true
  }
  lifecycle {
    ignore_changes = [desired_count] # owned by autoscaling after the first apply
  }
  depends_on = [aws_lb_listener.https]
}

resource "aws_ecs_task_definition" "psp" {
  family                   = "${var.name}-psp"
  requires_compatibilities = ["FARGATE"]
  network_mode             = "awsvpc"
  cpu                      = 256
  memory                   = 512
  execution_role_arn       = aws_iam_role.execution.arn
  runtime_platform {
    operating_system_family = "LINUX"
    cpu_architecture        = "ARM64"
  }
  container_definitions = jsonencode([{
    name             = "psp"
    image            = var.image
    essential        = true
    portMappings     = [{ containerPort = 8090, protocol = "tcp" }]
    environment      = [{ name = "APP_ROLE", value = "psp" }]
    logConfiguration = local.log["psp"]
  }])
}

resource "aws_ecs_service" "psp" {
  name            = "psp"
  cluster         = aws_ecs_cluster.main.id
  task_definition = aws_ecs_task_definition.psp.arn
  desired_count   = 1 # state is in memory: one instance, on purpose
  launch_type     = "FARGATE"
  network_configuration {
    subnets          = aws_subnet.private[*].id
    security_groups  = [aws_security_group.psp.id]
    assign_public_ip = false
  }
  service_registries {
    registry_arn = aws_service_discovery_service.psp.arn
  }
}
