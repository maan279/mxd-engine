package dev.mxd.engine.core

import java.io.File

/** Builds the QEMU command line. Pure, so it can be tested. */
object QemuCommand {
    const val API_PORT = 23750
    const val GUEST_API_PORT = 2375

    fun build(
        qemu: File, dir: File, ramMb: Int, cpus: Int, kvm: Boolean, apiPort: Int = API_PORT,
    ): List<String> = buildList {
        add(qemu.path)
        add("-M"); add(if (kvm) "virt,gic-version=host" else "virt,gic-version=3")
        if (kvm) {
            add("-accel"); add("kvm"); add("-cpu"); add("host")
        } else {
            // A concrete core is much faster to emulate than "max", which adds pointer signing.
            add("-accel"); add("tcg,thread=multi,tb-size=256"); add("-cpu"); add("cortex-a76")
        }
        add("-smp"); add("$cpus"); add("-m"); add("$ramMb")
        add("-nodefaults"); add("-display"); add("none"); add("-no-reboot")
        add("-kernel"); add("$dir/kernel")
        add("-append")
        add("console=ttyAMA0 root=/dev/vda ro rootfstype=squashfs init=/usr/lib/mxd/boot quiet loglevel=4 mitigations=off")
        disk("sys", "$dir/system.img", "readonly=on")
        disk("data", "$dir/data.img", "discard=unmap,cache=writeback")
        disk("cfg", "$dir/config.img", "readonly=on")
        add("-netdev"); add("user,id=n0,hostfwd=tcp:127.0.0.1:$apiPort-:$GUEST_API_PORT")
        add("-device"); add("virtio-net-pci,netdev=n0,romfile=")
        add("-device"); add("virtio-rng-pci")
        add("-qmp"); add("unix:$dir/qmp.sock,server=on,wait=off")
        add("-serial"); add("file:$dir/console.log")
    }

    // The guest finds its disks by order: vda is the system, vdb the data, vdc the settings.
    private fun MutableList<String>.disk(id: String, path: String, options: String) {
        add("-drive"); add("if=none,id=$id,file=$path,format=raw,$options")
        add("-device"); add("virtio-blk-pci,drive=$id")
    }
}
