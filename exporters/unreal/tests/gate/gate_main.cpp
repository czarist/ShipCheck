#include <iostream>
#include <string>
#include <vector>

#include "gate.h"

int main(int argc, char** argv) {
  const std::vector<std::string> args(argv + 1, argv + argc);
  return shipcheck::tools::Gate::Run(args, std::cout, std::cerr);
}
