output "api_url" {
  value = "https://${aws_lb.api.dns_name}"
}

output "token_url" {
  description = "Client-credentials token endpoint for merchant servers."
  value       = "https://${aws_cognito_user_pool_domain.merchants.domain}.auth.${var.region}.amazoncognito.com/oauth2/token"
}

output "merchant_client_ids" {
  description = "Insert each into merchants.oauth_client_id to link it to a merchant."
  value       = { for k, c in aws_cognito_user_pool_client.merchant : k => c.id }
}

output "db_endpoint" {
  value = aws_db_instance.main.address
}

output "dead_letter_queues" {
  value = { for k, q in aws_sqs_queue.dlq : k => q.url }
}
