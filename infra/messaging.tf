# One FIFO topic, fanned out to one FIFO queue per consumer. Each queue has its own dead-letter queue, so a
# consumer that keeps failing on a message parks it there instead of blocking its merchant's group forever.

resource "aws_sns_topic" "events" {
  name                        = "payment-events.fifo"
  fifo_topic                  = true
  content_based_deduplication = false # the publisher sets MessageDeduplicationId = event id
  kms_master_key_id           = "alias/aws/sns"
}

locals {
  consumers = {
    history       = "payment-history"
    notifications = "merchant-notifications"
  }
}

resource "aws_sqs_queue" "dlq" {
  for_each                  = local.consumers
  name                      = "${each.value}-dlq.fifo"
  fifo_queue                = true
  message_retention_seconds = 1209600 # 14 days to investigate and redrive
  sqs_managed_sse_enabled   = true
}

resource "aws_sqs_queue" "consumer" {
  for_each                   = local.consumers
  name                       = "${each.value}.fifo"
  fifo_queue                 = true
  deduplication_scope        = "messageGroup"
  fifo_throughput_limit      = "perMessageGroupId" # high-throughput FIFO: the limit is per merchant
  visibility_timeout_seconds = 30
  receive_wait_time_seconds  = 20
  sqs_managed_sse_enabled    = true
  redrive_policy             = jsonencode({
    deadLetterTargetArn = aws_sqs_queue.dlq[each.key].arn
    maxReceiveCount     = 5
  })
}

resource "aws_sqs_queue_policy" "from_topic" {
  for_each  = local.consumers
  queue_url = aws_sqs_queue.consumer[each.key].id
  policy    = jsonencode({
    Version   = "2012-10-17"
    Statement = [{
      Effect    = "Allow"
      Principal = { Service = "sns.amazonaws.com" }
      Action    = "sqs:SendMessage"
      Resource  = aws_sqs_queue.consumer[each.key].arn
      Condition = { ArnEquals = { "aws:SourceArn" = aws_sns_topic.events.arn } }
    }]
  })
}

resource "aws_sns_topic_subscription" "consumer" {
  for_each             = local.consumers
  topic_arn            = aws_sns_topic.events.arn
  protocol             = "sqs"
  endpoint             = aws_sqs_queue.consumer[each.key].arn
  raw_message_delivery = true
}

resource "aws_cloudwatch_metric_alarm" "dlq_not_empty" {
  for_each            = local.consumers
  alarm_name          = "${var.name}-${each.key}-dlq-not-empty"
  alarm_description   = "Messages in the ${each.key} dead-letter queue. See docs/runbook.md#dead-letter-queue."
  namespace           = "AWS/SQS"
  metric_name         = "ApproximateNumberOfMessagesVisible"
  dimensions          = { QueueName = aws_sqs_queue.dlq[each.key].name }
  statistic           = "Maximum"
  period              = 60
  evaluation_periods  = 1
  threshold           = 0
  comparison_operator = "GreaterThanThreshold"
  treat_missing_data  = "notBreaching"
}
