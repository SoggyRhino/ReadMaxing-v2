terraform {
  required_version = ">= 1.6.0"

  # To enable OCI Object Storage remote state, uncomment below and see backend.hcl.example:
  # backend "s3" {}

  required_providers {
    oci = {
      source  = "oracle/oci"
      version = ">= 6.0.0"
    }
  }
}
