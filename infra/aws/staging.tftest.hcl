mock_provider "aws" {}
variables {
  reviewed_monthly_usd = 1
  alert_email          = "lab@example.invalid"
}
run "private_database" {
  command = plan
  assert {
    condition     = !aws_db_instance.lab.publicly_accessible && aws_db_instance.lab.storage_encrypted && aws_db_instance.lab.deletion_protection
    error_message = "Database exposure, encryption or deletion guard failed."
  }
}
run "reject_over_limit" {
  command = plan
  variables {
    reviewed_monthly_usd = 51
  }
  expect_failures = [var.reviewed_monthly_usd]
}
