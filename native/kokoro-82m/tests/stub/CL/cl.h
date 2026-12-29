// SPDX-License-Identifier: GPL-3.0-or-later
#pragma once
// Only the host test adds this path to its includes. No Android target uses it.
#include <cstddef>
#include <cstdint>
#define CL_API_CALL
using cl_int=int;
using cl_uint=unsigned;
using cl_ulong=uint64_t;
using cl_half=uint16_t;
using cl_bool=unsigned;
using cl_profiling_info=unsigned;
using cl_event=struct _cl_event*;
using cl_mem=struct _cl_mem*;
using cl_kernel=struct _cl_kernel*;
using cl_program=struct _cl_program*;
using cl_command_queue=struct _cl_command_queue*;
using cl_device_id=struct _cl_device_id*;
using cl_platform_id=struct _cl_platform_id*;
using cl_context=struct _cl_context*;
constexpr int CL_SUCCESS=0, CL_FALSE=0, CL_TRUE=1, CL_INVALID_KERNEL=-48, CL_MEM_OBJECT_ALLOCATION_FAILURE=-4;
constexpr int CL_MEM_READ_WRITE=1, CL_QUEUE_CONTEXT=2;
constexpr cl_profiling_info CL_PROFILING_COMMAND_START=1, CL_PROFILING_COMMAND_END=2;
extern "C" {
cl_int clReleaseEvent(cl_event);
cl_int clGetEventProfilingInfo(cl_event,cl_profiling_info,size_t,void*,size_t*);
cl_int clFinish(cl_command_queue);
cl_int clFlush(cl_command_queue);
cl_int clWaitForEvents(cl_uint,const cl_event*);
cl_int clEnqueueFillBuffer(cl_command_queue,cl_mem,const void*,size_t,size_t,size_t,cl_uint,const cl_event*,cl_event*);
cl_int clEnqueueReadBuffer(cl_command_queue,cl_mem,cl_bool,size_t,size_t,void*,cl_uint,const cl_event*,cl_event*);
cl_int clEnqueueWriteBuffer(cl_command_queue,cl_mem,cl_bool,size_t,size_t,const void*,cl_uint,const cl_event*,cl_event*);
cl_int clEnqueueNDRangeKernel(cl_command_queue,cl_kernel,cl_uint,const size_t*,const size_t*,const size_t*,cl_uint,const cl_event*,cl_event*);
cl_int clReleaseKernel(cl_kernel);
cl_int clReleaseMemObject(cl_mem);
cl_int clReleaseProgram(cl_program);
cl_int clSetKernelArg(cl_kernel,cl_uint,size_t,const void*);
cl_kernel clCreateKernel(cl_program,const char*,cl_int*);
cl_mem clCreateBuffer(cl_context,int,size_t,void*,cl_int*);
cl_int clGetCommandQueueInfo(cl_command_queue,int,size_t,void*,size_t*);

using cl_program_build_info=int;
using cl_command_queue_info=int;
using cl_mem_flags=int;
constexpr int CL_QUEUE_DEVICE=3, CL_PROGRAM_BUILD_LOG=4, CL_INVALID_MEM_OBJECT=-38;
cl_int clGetProgramBuildInfo(cl_program,cl_device_id,cl_program_build_info,size_t,void*,size_t*);
cl_program clCreateProgramWithSource(cl_context,cl_uint,const char**,const size_t*,cl_int*);
cl_int clBuildProgram(cl_program,cl_uint,const cl_device_id*,const char*,void (*)(cl_program,void*),void*);
}

using cl_context_info=unsigned;
using cl_command_queue_properties=uint64_t;
constexpr int CL_MEM_READ_ONLY=4, CL_MEM_COPY_HOST_PTR=32, CL_CONTEXT_DEVICES=0x1081;
extern "C" {
cl_int clGetContextInfo(cl_context,cl_context_info,size_t,void*,size_t*);
cl_command_queue clCreateCommandQueue(cl_context,cl_device_id,cl_command_queue_properties,cl_int*);
cl_int clReleaseCommandQueue(cl_command_queue);
}
