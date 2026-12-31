// 通用 native hook 跳板（AArch64）。
//
// DobbyHook 需要「replace」是一个签名与被 hook 函数完全一致的函数指针，否则
// 入参寄存器会被破坏。C 里写不出通用签名，所以这里用汇编写 24 个固定跳板：
//
//   1. 保存 x0-x8 与 q0-q7（覆盖全部整型/浮点入参寄存器）；
//   2. 调 bd_record_call 记录入参，调 bd_push_pending 记下「原始返回地址」；
//   3. 原样恢复寄存器，把 sp 还原成进入跳板时的值（栈上参数因此原位可见），
//      把 x30 改成续点，然后直接跳到原始函数；
//   4. 原始函数 ret 回到续点，用 bd_record_return 补写返回值并取回真实返回地址。
//
// 因为跳转前 sp 被完全还原，所以 >8 个参数、va_list、结构体返回都正常工作。

    .text
    .arch armv8-a

// 栈帧布局（0xE0）：
//   0x00 x0 x1     0x10 x2 x3     0x20 x4 x5     0x30 x6 x7
//   0x40 x8 x9     0x50 q0 q1     0x70 q2 q3     0x90 q4 q5
//   0xB0 q6 q7     0xD0 x29 x30
// x0..x7 在 0x00..0x38 连续排列，正好可以直接当作 uint64_t args[8] 传给 C。

    .macro  BD_STUB num
    .p2align 4
    .global bd_stub_\num
    .hidden bd_stub_\num
    .type   bd_stub_\num, %function
bd_stub_\num:
    sub     sp, sp, #0xE0
    stp     x29, x30, [sp, #0xD0]
    stp     x0, x1, [sp, #0x00]
    stp     x2, x3, [sp, #0x10]
    stp     x4, x5, [sp, #0x20]
    stp     x6, x7, [sp, #0x30]
    stp     x8, x9, [sp, #0x40]
    stp     q0, q1, [sp, #0x50]
    stp     q2, q3, [sp, #0x70]
    stp     q4, q5, [sp, #0x90]
    stp     q6, q7, [sp, #0xB0]

    mov     x0, #\num
    mov     x1, sp                  // &args[0]
    bl      bd_record_call          // -> w0 = 记录下标

    mov     w1, w0
    ldr     x0, [sp, #0xD8]         // 进入跳板时的 x30
    bl      bd_push_pending
    cbnz    w0, 2f                  // 嵌套太深：放弃返回值捕获
    adr     x30, bd_resume_\num
    b       3f
2:
    ldr     x30, [sp, #0xD8]        // 放弃捕获时要把真实返回地址还回去
3:
    ldp     x0, x1, [sp, #0x00]
    ldp     x2, x3, [sp, #0x10]
    ldp     x4, x5, [sp, #0x20]
    ldp     x6, x7, [sp, #0x30]
    ldp     x8, x9, [sp, #0x40]
    ldp     q0, q1, [sp, #0x50]
    ldp     q2, q3, [sp, #0x70]
    ldp     q4, q5, [sp, #0x90]
    ldp     q6, q7, [sp, #0xB0]
    ldp     x29, xzr, [sp, #0xD0]

    adrp    x16, bd_origins
    add     x16, x16, :lo12:bd_origins
    ldr     x16, [x16, #(\num * 8)]

    add     sp, sp, #0xE0           // 还原调用者的 sp：栈上参数原位可见
    br      x16

    .p2align 4
bd_resume_\num:
    sub     sp, sp, #32
    str     x0, [sp]                // 保住返回值
    mov     x0, sp
    bl      bd_record_return        // -> x0 = 真实返回地址
    mov     x16, x0
    ldr     x0, [sp]
    add     sp, sp, #32
    br      x16
    .size   bd_stub_\num, . - bd_stub_\num
    .endm

    BD_STUB 0
    BD_STUB 1
    BD_STUB 2
    BD_STUB 3
    BD_STUB 4
    BD_STUB 5
    BD_STUB 6
    BD_STUB 7
    BD_STUB 8
    BD_STUB 9
    BD_STUB 10
    BD_STUB 11
    BD_STUB 12
    BD_STUB 13
    BD_STUB 14
    BD_STUB 15
    BD_STUB 16
    BD_STUB 17
    BD_STUB 18
    BD_STUB 19
    BD_STUB 20
    BD_STUB 21
    BD_STUB 22
    BD_STUB 23

    .section .note.GNU-stack,"",%progbits
