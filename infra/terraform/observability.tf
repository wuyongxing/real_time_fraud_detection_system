resource "aws_cloudwatch_log_group" "application" {
  name              = "/${var.project_name}/${var.environment}/app"
  retention_in_days = var.log_retention_days
}

resource "aws_cloudwatch_log_metric_filter" "fraud_alerts" {
  name           = "${local.name}-fraud-alerts"
  log_group_name = aws_cloudwatch_log_group.application.name
  pattern        = "{ $.event = \"FRAUD_ALERT\" }"

  metric_transformation {
    name          = "FraudAlerts"
    namespace     = "FraudDetection"
    value         = "1"
    default_value = "0"
  }
}

resource "aws_cloudwatch_metric_alarm" "fraud_alerts" {
  alarm_name          = "${local.name}-fraud-alert-detected"
  alarm_description   = "At least one fraud alert was emitted by the detection service"
  comparison_operator = "GreaterThanOrEqualToThreshold"
  evaluation_periods  = 1
  metric_name         = aws_cloudwatch_log_metric_filter.fraud_alerts.metric_transformation[0].name
  namespace           = aws_cloudwatch_log_metric_filter.fraud_alerts.metric_transformation[0].namespace
  period              = 60
  statistic           = "Sum"
  threshold           = 1
  treat_missing_data  = "notBreaching"
  alarm_actions       = [aws_sns_topic.alerts.arn]
}

resource "aws_cloudwatch_metric_alarm" "dead_letter_queue" {
  alarm_name          = "${local.name}-dlq-not-empty"
  alarm_description   = "The transaction dead-letter queue contains messages that need investigation"
  comparison_operator = "GreaterThanThreshold"
  evaluation_periods  = 1
  metric_name         = "ApproximateNumberOfMessagesVisible"
  namespace           = "AWS/SQS"
  period              = 60
  statistic           = "Maximum"
  threshold           = 0
  treat_missing_data  = "notBreaching"
  dimensions = {
    QueueName = aws_sqs_queue.dlq.name
  }
  alarm_actions = [aws_sns_topic.alerts.arn]
}
