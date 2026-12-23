#pragma once

#include <functional>
#include <memory>
#include <istream>
#include <string>
#include <utility>
#include <vector>

namespace am {

struct XmlNode {
    std::string name, text;
    std::vector<std::pair<std::string, std::string>> attrs;
    std::vector<std::unique_ptr<XmlNode>> children;

    XmlNode() = default;
    XmlNode(const XmlNode&) = delete;
    XmlNode& operator=(const XmlNode&) = delete;
    ~XmlNode();

    const char* attr(const char* key) const;
    const XmlNode* child(const char* name) const;
};

std::unique_ptr<XmlNode> ParseXml(const std::string& text, std::string* error);
using XmlChild = std::function<void(const XmlNode& root, const XmlNode& child)>;
std::unique_ptr<XmlNode> ParseXml(std::istream& source, std::string* error, const XmlChild& onChild);

}
