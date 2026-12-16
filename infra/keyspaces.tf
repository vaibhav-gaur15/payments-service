# Transaction history in Amazon Keyspaces (managed Cassandra). Same table the app creates locally.
resource "aws_keyspaces_keyspace" "history" {
  name = "payments_history"
}

resource "aws_keyspaces_table" "events_by_merchant_day" {
  keyspace_name = aws_keyspaces_keyspace.history.name
  table_name    = "events_by_merchant_day"

  schema_definition {
    column {
      name = "merchant_id"
      type = "bigint"
    }
    column {
      name = "day"
      type = "date"
    }
    column {
      name = "occurred_at"
      type = "timestamp"
    }
    column {
      name = "event_id"
      type = "uuid"
    }
    column {
      name = "type"
      type = "text"
    }
    column {
      name = "payment_id"
      type = "uuid"
    }
    column {
      name = "refund_id"
      type = "uuid"
    }
    column {
      name = "amount_minor"
      type = "bigint"
    }
    column {
      name = "currency"
      type = "text"
    }

    partition_key {
      name = "merchant_id"
    }
    partition_key {
      name = "day"
    }
    clustering_key {
      name     = "occurred_at"
      order_by = "DESC"
    }
    clustering_key {
      name     = "event_id"
      order_by = "ASC"
    }
  }

  capacity_specification {
    throughput_mode = "PAY_PER_REQUEST"
  }

  point_in_time_recovery {
    status = "ENABLED"
  }
}
