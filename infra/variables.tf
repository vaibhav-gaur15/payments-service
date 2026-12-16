variable "name" {
  description = "Prefix for every resource."
  type        = string
  default     = "payments"
}

variable "region" {
  type    = string
  default = "ap-south-1"
}

variable "image" {
  description = "Container image for all roles (api, psp), e.g. <account>.dkr.ecr.<region>.amazonaws.com/payments-service:<sha>."
  type        = string
}

variable "vpc_cidr" {
  type    = string
  default = "10.40.0.0/16"
}

variable "api_cpu" {
  type    = number
  default = 512
}

variable "api_memory" {
  type    = number
  default = 1024
}

variable "api_min_tasks" {
  type    = number
  default = 2
}

variable "api_max_tasks" {
  type    = number
  default = 10
}

variable "db_instance_class" {
  type    = string
  default = "db.t4g.medium"
}

variable "merchant_clients" {
  description = "One Cognito app client (client-credentials) per merchant integration."
  type        = set(string)
  default     = ["merchant-a", "merchant-b"]
}

variable "certificate_arn" {
  description = "ACM certificate for the HTTPS listener."
  type        = string
}
