// A pretend dvbv5-scan for testing USB tuner scans without a tuner. It prints and writes what the
// real one (v4l-utils) does for a US tuner: progress on stdout, bad signals on stderr, channels
// with VCHANNEL numbers. In C because the real one's output buffering is part of what's tested.
//
//   mkdir -p /tmp/fakebin && cc -o /tmp/fakebin/dvbv5-scan linux/dev/fake-dvbv5-scan.c
//   sudo mkdir -p /dev/dvb/adapter0 && sudo touch /dev/dvb/adapter0/frontend0   # a pretend tuner
#include <stdio.h>
#include <string.h>
#include <unistd.h>

int main(int argc, char **argv) {
    const char *out = "dvb_channel.conf";
    int verbose = 0;
    for (int i = 1; i < argc; i++) {
        if (!strcmp(argv[i], "-v")) verbose = 1;
        if (!strcmp(argv[i], "-o") && i + 1 < argc) out = argv[++i];
    }
    const char *names[] = {"WCBS-HD", "WNBC-HD", "WABC-HD", "WNET-HD"};
    const char *numbers[] = {"2.1", "4.1", "7.1", "13.1"};
    for (int n = 1; n <= 68; n++) {
        printf("Scanning frequency #%d %d\n", n, 57000000 + n * 6000000);
        if (n % 16 == 0) {
            if (verbose) printf("Virtual channel %s, name = %s\n", numbers[n / 16 - 1], names[n / 16 - 1]);
        } else {
            fprintf(stderr, "ERROR    Frontend: no lock on this frequency\n");
        }
        usleep(150000);
    }
    FILE *f = fopen(out, "w");
    if (!f) return 1;
    for (int i = 0; i < 4; i++)
        fprintf(f, "[%s]\n\tVCHANNEL = %s\n\tSERVICE_ID = 3\n\tVIDEO_PID = 49\n\tAUDIO_PID = 52 53\n\tFREQUENCY = %d\n\tMODULATION = VSB/8\n\tINVERSION = AUTO\n\tDELIVERY_SYSTEM = ATSC\n\n", names[i], numbers[i], 153000000 + i * 96000000);
    fclose(f);
    return 0;
}
