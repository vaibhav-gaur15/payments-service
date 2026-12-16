# OAuth 2.0 client credentials for merchant servers. Cognito issues the JWTs; the API validates them against
# the pool's JWKS and checks scopes. No end users sign in here, so the pool has no user-facing settings.

resource "aws_cognito_user_pool" "merchants" {
  name = "${var.name}-merchants"
}

resource "aws_cognito_user_pool_domain" "merchants" {
  domain       = "${var.name}-${data.aws_caller_identity.current.account_id}"
  user_pool_id = aws_cognito_user_pool.merchants.id
}

# Scopes arrive in tokens as "payments/write" and "payments/read", which is what SecurityConfig checks.
resource "aws_cognito_resource_server" "payments" {
  identifier   = "payments"
  name         = "payments"
  user_pool_id = aws_cognito_user_pool.merchants.id

  scope {
    scope_name        = "write"
    scope_description = "Create payments and refunds"
  }
  scope {
    scope_name        = "read"
    scope_description = "Read payments, history and summaries"
  }
}

resource "aws_cognito_user_pool_client" "merchant" {
  for_each                             = var.merchant_clients
  name                                 = each.value
  user_pool_id                         = aws_cognito_user_pool.merchants.id
  generate_secret                      = true
  allowed_oauth_flows                  = ["client_credentials"]
  allowed_oauth_flows_user_pool_client = true
  allowed_oauth_scopes                 = [for s in aws_cognito_resource_server.payments.scope_identifiers : s]
  access_token_validity                = 15
  token_validity_units {
    access_token = "minutes"
  }
  explicit_auth_flows = ["ALLOW_REFRESH_TOKEN_AUTH"]
}
