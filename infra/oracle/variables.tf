variable "oci_tenancy_ocid" {
  description = "OCI tenancy OCID."
  type        = string
}

variable "oci_user_ocid" {
  description = "OCI user OCID."
  type        = string
}

variable "oci_fingerprint" {
  description = "OCI API key fingerprint."
  type        = string
}

variable "oci_private_key_path" {
  description = "Local filesystem path to the OCI API private key (.pem)."
  type        = string
}

variable "oci_region" {
  description = "OCI region identifier (e.g. us-chicago-1)."
  type        = string
}

variable "oci_compartment_ocid" {
  description = "Target OCI compartment OCID. Defaults to oci_tenancy_ocid when empty."
  type        = string
  default     = ""
}

variable "project_name" {
  description = "Prefix used for OCI resource display names and DNS labels."
  type        = string
  default     = "readmaxing"

  validation {
    condition = (
      can(regex("^[a-zA-Z]", var.project_name)) &&
      length(replace(lower(var.project_name), "/[^a-z0-9]/", "")) > 0
    )
    error_message = "project_name must start with an ASCII letter and contain alphanumeric characters for OCI DNS labels."
  }
}

variable "ssh_public_key" {
  description = "SSH public key installed for the default ubuntu user."
  type        = string
}

variable "ssh_allowed_cidrs" {
  description = "CIDR blocks permitted to SSH (port 22) into the VM (e.g. [\"203.0.113.10/32\"])."
  type        = list(string)

  validation {
    condition = (
      length(var.ssh_allowed_cidrs) > 0 &&
      alltrue([
        for cidr in var.ssh_allowed_cidrs :
        can(cidrhost(cidr, 0)) && !contains(["0.0.0.0/0", "::/0"], trimspace(cidr))
      ])
    )
    error_message = "ssh_allowed_cidrs must contain at least one valid, non-open CIDR block (0.0.0.0/0 and ::/0 are not permitted)."
  }
}

variable "enable_http_https" {
  description = "Whether to open TCP ports 80 and 443 in the OCI security list and OS firewall."
  type        = bool
  default     = false
}

variable "extra_tcp_ports" {
  description = "Additional public TCP ports to open on the VM."
  type        = list(number)
  default     = []

  validation {
    condition = alltrue([
      for port in var.extra_tcp_ports :
      port >= 1 && port <= 65535 && floor(port) == port
    ])
    error_message = "extra_tcp_ports entries must be integers between 1 and 65535."
  }
}

variable "availability_domain_index" {
  description = "Zero-based index into the region's availability domains list."
  type        = number
  default     = 0
}

variable "instance_shape" {
  description = "OCI compute instance shape (e.g. VM.Standard.A1.Flex or VM.Standard.E2.1.Micro)."
  type        = string
  default     = "VM.Standard.A1.Flex"
}

variable "instance_ocpus" {
  description = "Number of OCPUs for Flex shapes."
  type        = number
  default     = 2
}

variable "instance_memory_gb" {
  description = "Memory in GB for Flex shapes."
  type        = number
  default     = 12
}

variable "boot_volume_size_gb" {
  description = "Boot volume size in GB (OCI minimum is 50 GB)."
  type        = number
  default     = 50
}

variable "ubuntu_version" {
  description = "Canonical Ubuntu OS version to look up in OCI."
  type        = string
  default     = "24.04"
}

variable "vcn_cidr" {
  description = "CIDR block for the VCN."
  type        = string
  default     = "10.0.0.0/16"
}

variable "subnet_cidr" {
  description = "CIDR block for the public subnet."
  type        = string
  default     = "10.0.1.0/24"
}
