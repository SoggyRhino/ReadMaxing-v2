output "instance_id" {
  description = "OCID of the Oracle compute instance."
  value       = oci_core_instance.vm.id
}

output "public_ip" {
  description = "Public IPv4 address of the Oracle compute instance."
  value       = oci_core_instance.vm.public_ip
}

output "private_ip" {
  description = "Private IPv4 address of the Oracle compute instance."
  value       = oci_core_instance.vm.private_ip
}

output "availability_domain" {
  description = "Availability domain where the instance is running."
  value       = oci_core_instance.vm.availability_domain
}

output "ssh_command" {
  description = "SSH command to connect to the Oracle VM."
  value       = "ssh ubuntu@${oci_core_instance.vm.public_ip}"
}

output "vcn_id" {
  description = "OCID of the VCN."
  value       = oci_core_vcn.main.id
}

output "subnet_id" {
  description = "OCID of the public subnet."
  value       = oci_core_subnet.public.id
}
