package libcore

import (
	"net"
	"strings"
	"sync"

	tun "github.com/sagernet/sing-tun"
	"github.com/sagernet/sing/common/control"
	"github.com/sagernet/sing/common/x/list"
)

type interfaceMonitorStub struct {
	myInterfacesAccess sync.Mutex
	myInterfaces       []string
}

func (s *interfaceMonitorStub) Start() error {
	return nil
}

func (s *interfaceMonitorStub) Close() error {
	return nil
}

func (s *interfaceMonitorStub) DefaultInterface() *control.Interface {
	// Never return nil: sing-box NetworkManager calls pauseManager.NetworkPause()
	// when DefaultInterface() is nil, which brings WireGuard endpoints permanently Down.
	if intfBox != nil {
		if ifaces, err := boxPlatformInterfaceInstance.NetworkInterfaces(); err == nil {
			var best *control.Interface
			bestScore := -1
			for _, item := range ifaces {
				iface := item.Interface
				if iface.Name == "" || iface.Flags&net.FlagUp == 0 || iface.Flags&net.FlagLoopback != 0 {
					continue
				}
				if strings.HasPrefix(iface.Name, "tun") || strings.HasPrefix(iface.Name, "dummy") || s.isMyInterface(iface.Name) {
					continue
				}
				score := 0
				hasV4 := false
				hasV6 := false
				for _, prefix := range iface.Addresses {
					addr := prefix.Addr()
					if !addr.IsGlobalUnicast() {
						continue
					}
					if addr.Is4() {
						hasV4 = true
					} else if addr.Is6() {
						hasV6 = true
					}
				}
				if hasV4 {
					score += 4
				}
				if hasV6 {
					score += 2
				}
				if strings.HasPrefix(iface.Name, "wlan") || strings.HasPrefix(iface.Name, "eth") {
					score += 2
				} else if strings.HasPrefix(iface.Name, "rmnet") || strings.HasPrefix(iface.Name, "ccmni") || strings.HasPrefix(iface.Name, "pdp") {
					score += 1
				}
				if score > bestScore {
					candidate := iface
					best = &candidate
					bestScore = score
				}
			}
			if best != nil {
				return best
			}
		}
	}
	return &control.Interface{
		Index: 1,
		Name:  "default",
		Flags: net.FlagUp,
	}
}

func (s *interfaceMonitorStub) isMyInterface(interfaceName string) bool {
	s.myInterfacesAccess.Lock()
	defer s.myInterfacesAccess.Unlock()
	for _, name := range s.myInterfaces {
		if name == interfaceName {
			return true
		}
	}
	return false
}

func (s *interfaceMonitorStub) OverrideAndroidVPN() bool {
	return false
}

func (s *interfaceMonitorStub) AndroidVPNEnabled() bool {
	return false
}

func (s *interfaceMonitorStub) RegisterCallback(callback tun.DefaultInterfaceUpdateCallback) *list.Element[tun.DefaultInterfaceUpdateCallback] {
	return nil
}

func (s *interfaceMonitorStub) UnregisterCallback(element *list.Element[tun.DefaultInterfaceUpdateCallback]) {
}

func (s *interfaceMonitorStub) RegisterMyInterface(interfaceName string) {
	if interfaceName == "" {
		return
	}
	s.myInterfacesAccess.Lock()
	defer s.myInterfacesAccess.Unlock()
	for _, name := range s.myInterfaces {
		if name == interfaceName {
			return
		}
	}
	s.myInterfaces = append(s.myInterfaces, interfaceName)
}

func (s *interfaceMonitorStub) MyInterfaces() []string {
	s.myInterfacesAccess.Lock()
	defer s.myInterfacesAccess.Unlock()
	if len(s.myInterfaces) == 0 {
		return nil
	}
	return append([]string(nil), s.myInterfaces...)
}
