package com.ges.gamm.access;

import android.os.Bundle;

interface IMonitorService {
    void destroy() = 16777114;
    Bundle read(int operation, int pid) = 0;
}
