#include "python-runtime.h"
#include <stdio.h>
#include <string.h>
// Each argument is a MicroPython script whose exact stdout must match the file with the ".out" suffix.
static char source[32768],expected[65536],output[16384];
static long read_file(const char *path,char *buffer,size_t capacity) {
    FILE *file=fopen(path,"rb");
    if (!file) return -1;
    size_t length=fread(buffer,1,capacity-1,file);
    int complete=feof(file);
    fclose(file);
    if (!complete) return -1;
    buffer[length]=0;
    return (long)length;
}
static int check_script(const char *script_path) {
    char expected_path[512];
    size_t length=strlen(script_path);
    if (length<4 || length>=sizeof(expected_path)-4 || strcmp(script_path+length-3,".py")!=0) {
        fprintf(stderr,"Not a .py script: %s\n",script_path);
        return 1;
    }
    memcpy(expected_path,script_path,length-3);
    strcpy(expected_path+length-3,".out");
    long source_length=read_file(script_path,source,sizeof(source));
    long expected_length=read_file(expected_path,expected,sizeof(expected));
    if (source_length<=0 || expected_length<0) {
        fprintf(stderr,"Cannot read %s or %s (size limits apply)\n",script_path,expected_path);
        return 1;
    }
    size_t written=0;
    int status=nodellm_python_run(source,(size_t)source_length,NULL,0,output,sizeof(output)-1,&written);
    output[written]=0;
    if (status!=0 || written!=(size_t)expected_length || memcmp(output,expected,written)!=0) {
        fprintf(stderr,"FAIL %s (status %d)\n--- expected\n%s\n--- actual\n%s\n",script_path,status,expected,output);
        return 1;
    }
    printf("PASS %s\n",script_path);
    return 0;
}
int run_script_expectations(int count,char **paths) {
    int failures=0;
    for (int index=0;index<count;index++) failures+=check_script(paths[index]);
    return failures;
}
